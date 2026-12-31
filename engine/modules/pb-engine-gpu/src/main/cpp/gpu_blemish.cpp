#include "gpu_blemish.h"
#include <algorithm>
#include <cmath>
#include <limits>
namespace pb::gpu {
namespace {
constexpr int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
float faceWidth(const std::vector<float>& xyz,int w){float lo=std::numeric_limits<float>::max(),hi=-lo;for(int i:oval){lo=std::min(lo,xyz[i*3]*w);hi=std::max(hi,xyz[i*3]*w);}return std::max(8.f,hi-lo);}
int radius(double fw,int ref){return std::max(1,static_cast<int>(std::floor(ref*fw/400.+.5)));}
struct Held {Image image;StageKey key;size_t slot;};
class Rig {
    CachedStageRuntime& r_;std::vector<Image> held_;int rank_,index_=0,w_,h_;
public:
    Rig(CachedStageRuntime& r,int rank,int w,int h):r_(r),rank_(rank),w_(w),h_(h){held_.reserve(128);}
    ~Rig(){for(const auto& i:held_)if(i.id)try{r_.release(i);}catch(...){}}
    void pin(const Image& i){r_.retain(i);held_.push_back(i);}
    template<class Build> Held produce(const std::string& id,const std::vector<KeyPart>& parts,Build&& build,bool keep=true){
        auto key=r_.key(id,parts);r_.checkpoint();Image image{};
        if(keep)if(auto hit=r_.lookup(key))image=*hit;
        const auto slot=held_.size();
        if(image.id){held_.push_back(image);return {image,std::move(key),slot};}
        image=build();held_.push_back(image);if(keep)r_.cache(key,image,rank_+index_++);return {image,std::move(key),slot};
    }
    void drop(const Held& h){if(held_[h.slot].id){r_.release(h.image);held_[h.slot].id=0;}}
    Image draw(const std::string& shader,ImageFormat format,const std::vector<Input>& inputs,const PassValues& values={}){
        r_.checkpoint();const auto out=r_.acquire(w_,h_,format,shader);try{r_.pass(shader,out,inputs,values);return out;}catch(...){r_.release(out);throw;}
    }
    Held blur(const std::string& tag,const Held& guide,int rad,ImageFormat format,const std::string& shader){
        const auto horizontal=produce(tag+".h",{guide.key.digest,rad},[&]{return draw(shader,format,{{"source",guide.image.texture}},PassValues().integer("uDir",0).integer("uRadius",rad));},false);
        const auto out=produce(tag,{guide.key.digest,rad},[&]{return draw(shader,format,{{"source",horizontal.image.texture}},PassValues().integer("uDir",1).integer("uRadius",rad));});drop(horizontal);return out;
    }
    Held maximum(const Held& guide,int rad,bool corrected){
        auto values=[&](int dir,int channel){return PassValues().integer("uDir",dir).integer("uRadius",rad).integer("uChannel",channel).integer("uCorrected",corrected?1:0);};
        const auto rows=produce("blemish.ref.row",{guide.key.digest,rad,corrected},[&]{return draw("blemish_max",R16F,{{"source",guide.image.texture}},values(0,1));},false);
        const auto out=produce("blemish.ref",{guide.key.digest,rad,corrected},[&]{return draw("blemish_max",R16F,{{"source",rows.image.texture}},values(1,0));});drop(rows);return out;
    }
};
}
std::array<int,4> blemishBounds(int w,int h,const std::vector<float>& xyz,const MaskData& mask,const CancelCheck& check){
    if(w<1||h<1||w>32768||h>32768||xyz.size()!=1434||mask.width<1||mask.height<1||mask.width>4096||mask.height>4096||mask.weights.size()!=static_cast<size_t>(mask.width)*mask.height)throw ResourceError("GL_ERROR","Invalid blemish bounds packet");
    for(float v:xyz)if(!std::isfinite(v)||std::abs(v)>16)throw ResourceError("GL_ERROR","Invalid blemish landmark");
    float left=static_cast<float>(w),top=static_cast<float>(h),right=0,bottom=0;
    for(int i:oval){left=std::min(left,xyz[i*3]*w);right=std::max(right,xyz[i*3]*w);top=std::min(top,xyz[i*3+1]*h);bottom=std::max(bottom,xyz[i*3+1]*h);}
    const float fw=std::max(8.f,right-left);
    float l8=static_cast<float>(w),r8=0,t8=static_cast<float>(h),b8=0,l0=l8,r0=0,t0=t8,b0=0;
    for(int y=0;y<mask.height;++y){if(check)check();for(int x=0;x<mask.width;++x){
        const float value=mask.weights[y*mask.width+x],px=static_cast<float>(x)*w/mask.width,px1=(x+1.f)*w/mask.width,py=static_cast<float>(y)*h/mask.height,py1=(y+1.f)*h/mask.height;
        if(value>.8f){l8=std::min(l8,px);r8=std::max(r8,px1);t8=std::min(t8,py);b8=std::max(b8,py1);}
        if(value>.001f){l0=std::min(l0,px);r0=std::max(r0,px1);t0=std::min(t0,py);b0=std::max(b0,py1);}
    }}
    if(r8>l8){left=l8;right=r8;top=t8;bottom=b8;}else{left=l0;right=r0;top=t0;bottom=b0;}
    const float pad=fw*.06f+6.f;
    const int x0=std::clamp(static_cast<int>(std::floor(left-pad)),0,w),y0=std::clamp(static_cast<int>(std::floor(top-pad)),0,h);
    const int x1=std::clamp(static_cast<int>(std::ceil(right+pad)),x0,w),y1=std::clamp(static_cast<int>(std::ceil(bottom+pad)),y0,h);
    return {x0,y0,x1-x0,y1-y0};
}
Image executeBlemish(CachedStageRuntime& r,BlemishState& state,const Image& input,const BlemishRequest& q){
    r.checkpoint();if(q.rank>std::numeric_limits<int>::max()-128)throw ResourceError("GL_ERROR","Invalid blemish rank");
    for(double v:q.amounts)if(!std::isfinite(v)||v<0||v>1)throw ResourceError("GL_ERROR","Invalid blemish amount");
    const double strength=q.amounts[0],tone=q.amounts[1],face=q.amounts[2],neck=q.amounts[3];const bool corrected=q.healVersion==3;
    if(strength<=0&&(!corrected||tone<=0))return input;
    if(q.xyz.size()!=1434)throw ResourceError("GL_ERROR","Invalid blemish landmarks");
    for(float v:q.xyz)if(!std::isfinite(v)||std::abs(v)>16)throw ResourceError("GL_ERROR","Invalid blemish landmark");
    r.prepareMask();r.checkpoint();
    const auto roi=state.bounds.get(q.identity+"|"+std::to_string(input.width)+"x"+std::to_string(input.height)+"|blemish-bounds-v1",[&]{return blemishBounds(input.width,input.height,q.xyz,r.maskData(),[&]{r.checkpoint();});});
    const int x0=roi[0],y0=roi[1],w=roi[2],h=roi[3],width=input.width,height=input.height;const float fw=faceWidth(q.xyz,width);const auto shape=r.maskShape();
    Rig rig(r,q.rank,w,h);rig.pin(input);const ImageFormat rgba=q.precise?RGBA32F:RGBA16F,scoreFormat=q.precise?RG32F:RG16F;
    auto current=rig.produce("blemish.roi",{q.upstream,x0,y0,w,h},[&]{return rig.draw("blemish_copy",RGBA8,{{"source",input.texture}},PassValues().ivec2("uRoi",x0,y0));});
    const auto preRepair=current;
    auto maskTexture=[&]{return rig.produce("blemish.mask",{q.identity},[&]{return r.mask();});};
    auto protectTexture=[&]{return rig.produce("blemish.protect",{q.identity,x0,y0,w,h},[&]{return r.protection({x0,y0,w,h,width,height},q.xyz);});};
    if(strength>0){
        const int blurRadius=radius(fw,6),peakRadius=radius(fw,2);
        const auto blur=rig.blur("blemish.blur",current,blurRadius,rgba,"blemish_blur"),mask=maskTexture(),protect=protectTexture();
        const auto score=rig.produce("blemish.score",{q.upstream,q.identity,protect.key.digest,blurRadius,fw},[&]{return rig.draw("blemish_score",scoreFormat,
            {{"uIn",current.image.texture},{"uBlur",blur.image.texture},{"uMask",mask.image.texture},{"uProtect",protect.image.texture}},PassValues().ivec2("uRoi",x0,y0).ivec2("uImageSize",width,height).ivec2("uMaskSize",shape[0],shape[1]).scalar("uFaceWidth",fw));});
        const auto peak=rig.produce("blemish.peak",{score.key.digest,peakRadius},[&]{return rig.draw("blemish_nms",scoreFormat,{{"uScore",score.image.texture}},PassValues().integer("uRadius",peakRadius)
            .ivec2("uBand0",std::max(0,peakRadius-x0),std::max(0,peakRadius-y0)).ivec2("uBand1",std::min(w,width-peakRadius-x0),std::min(h,height-peakRadius-y0)));});
        const auto detection=r.key("blemish.detect",{q.upstream,q.identity,fw,peakRadius});
        const auto& candidates=state.candidates.get(detection.version+":"+detection.digest,[&]{return r.candidates(peak.image,x0,y0);});state.lastCandidates=candidates;
        if(candidates.empty()&&tone<=0)return input;
        if(!candidates.empty())current=rig.produce("blemish.repaired",{q.upstream,detection.digest,strength,corrected},[&]{
            const auto out=r.acquire(w,h,RGBA8,"blemish_repaired");
            try{
                const auto inputsKey=detection.version+":"+q.upstream+"|"+detection.digest+"|"+std::to_string(x0)+","+std::to_string(y0)+","+std::to_string(w)+"x"+std::to_string(h);
                const auto& inputs=state.inputs.get(inputsKey,[&]{
                    auto pixels=r.readArgb(current.image);
                    const auto bits=rig.produce("blemish.protect.bits",{protect.key.digest},[&]{return rig.draw("blemish_protect_bits",RGBA8,{{"source",protect.image.texture}});});
                    const auto bitPixels=r.readArgb(bits.image);rig.drop(bits);std::vector<uint8_t> low(bitPixels.size());
                    for(size_t i=0;i<low.size();++i)low[i]=((bitPixels[i]>>16)&255)!=0;
                    const auto& data=r.maskData();auto skin=resampleSkinMask(data.weights,data.width,data.height,x0,y0,w,h,width,height);
                    return BlemishRepairInputs{std::move(pixels),std::move(low),std::move(skin)};
                });
                std::vector<BlemishPoint> points;points.reserve(candidates.size());for(const auto& c:candidates)points.push_back({c.x,c.y});r.checkpoint();
                const auto pixels=repairBlemish(inputs.pixels,w,h,x0,y0,width,height,inputs.skin,inputs.protect,points,strength,fw,corrected,[&]{r.checkpoint();});r.uploadArgb(out,pixels);return out;
            }catch(...){r.release(out);throw;}
        });
        rig.drop(mask);rig.drop(protect);rig.drop(blur);rig.drop(score);rig.drop(peak);
    }
    if(tone>0){
        const auto base=current,mask=maskTexture(),protect=protectTexture();
        const auto planes=rig.produce("blemish.planes",{q.identity,base.key.digest,protect.key.digest},[&]{return rig.draw("blemish_planes",RG16F,
            {{"uIn",base.image.texture},{"uMask",mask.image.texture},{"uProtect",protect.image.texture}},PassValues().ivec2("uRoi",x0,y0).ivec2("uImageSize",width,height).ivec2("uMaskSize",shape[0],shape[1]));});
        const auto ref=rig.maximum(planes,radius(fw,4),corrected),refS=rig.blur("blemish.refs",ref,radius(fw,3),R16F,"blemish_box1"),blurRgb=rig.blur("blemish.blur.rep",base,radius(fw,6),RGBA16F,"blemish_blur");
        std::optional<Held> edges;
        if(corrected)edges=rig.produce("blemish.edges",{base.key.digest,fw},[&]{return rig.draw("blemish_edges",R16F,{{"uIn",base.image.texture}},PassValues().scalar("uFaceWidth",fw));});
        const bool mix=corrected&&(face!=1.||neck!=1.);const double chin=q.xyz[152*3+1]*height-.5;
        const float chin0=static_cast<float>(chin-fw*.04),chin1=static_cast<float>(chin+fw*.12);
        const auto next=rig.produce("blemish.compose",{q.identity,base.key.digest,planes.key.digest,refS.key.digest,blurRgb.key.digest,edges?edges->key.digest:std::string("none"),tone,corrected,mix,face,neck},[&]{
            return rig.draw("blemish_compose",RGBA8,{{"uIn",preRepair.image.texture},{"uRepaired",base.image.texture},{"uPlanes",planes.image.texture},{"uRefS",refS.image.texture},{"uBlurRGB",blurRgb.image.texture},
                {"uEdges",edges?edges->image.texture:refS.image.texture},{"uMask",mask.image.texture},{"uProtect",protect.image.texture}},PassValues().ivec2("uRoi",x0,y0).ivec2("uImageSize",width,height).ivec2("uMaskSize",shape[0],shape[1])
                .scalar("uTone",static_cast<float>(tone)).integer("uCorrected",corrected?1:0).integer("uMix",mix?1:0).scalar("uFace",static_cast<float>(face)).scalar("uNeck",static_cast<float>(neck)).scalar("uChin0",chin0).scalar("uChin1",chin1));
        });
        rig.drop(current);current=next;if(edges)rig.drop(*edges);rig.drop(mask);rig.drop(protect);rig.drop(planes);rig.drop(ref);rig.drop(refS);rig.drop(blurRgb);
    }
    r.checkpoint();const auto out=r.acquire(width,height,RGBA8,"blemish_out");
    try{r.pass("skin_composite",out,{{"uInput",input.texture},{"uRoiOut",current.image.texture}},PassValues().ivec2("uRoi",x0,y0));return out;}catch(...){r.release(out);throw;}
}
}
