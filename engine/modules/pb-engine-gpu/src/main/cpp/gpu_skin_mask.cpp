#include "gpu_skin_mask.h"
#include <algorithm>
#include <cmath>
#include <stdexcept>

namespace pb::gpu {
namespace {
constexpr int oval[] = {10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
    152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
void check(const CancelCheck& cancel) { if (cancel) cancel(); }
int rounded(float x) { return static_cast<int>(std::floor(static_cast<double>(x) + 0.5)); }
float smooth(float a, float b, float x) {
    const float t = std::clamp((x-a)/(b-a), 0.f, 1.f);
    return t*t*(3.f-2.f*t);
}
struct Bounds { float x0=1, y0=1, x1=0, y1=0; };
Bounds bounds(const std::vector<float>& xyz) {
    Bounds b;
    for (int i : oval) {
        b.x0=std::min(b.x0,xyz[i*3]); b.x1=std::max(b.x1,xyz[i*3]);
        b.y0=std::min(b.y0,xyz[i*3+1]); b.y1=std::max(b.y1,xyz[i*3+1]);
    }
    return b;
}
void box(const std::vector<float>& src, std::vector<float>& dst, int r, int w, int h, const CancelCheck& cancel) {
    std::vector<float> tmp(src.size());
    for (int y=0;y<h;++y) {
        check(cancel); float sum=0; int count=0;
        for (int i=0;i<=std::min(r,w-1);++i) { sum+=src[y*w+i]; ++count; }
        for (int x=0;x<w;++x) {
            dst[y*w+x]=sum/count;
            const int add=x+r+1, sub=x-r;
            if (add<w) { sum+=src[y*w+add]; ++count; }
            if (sub>=0) { sum-=src[y*w+sub]; --count; }
        }
    }
    for (int x=0;x<w;++x) {
        check(cancel); float sum=0; int count=0;
        for (int i=0;i<=std::min(r,h-1);++i) { sum+=dst[i*w+x]; ++count; }
        for (int y=0;y<h;++y) {
            tmp[y*w+x]=sum/count;
            const int add=y+r+1, sub=y-r;
            if (add<h) { sum+=dst[add*w+x]; ++count; }
            if (sub>=0) { sum-=dst[sub*w+x]; --count; }
        }
    }
    dst.swap(tmp);
}
std::vector<float> weight(const std::vector<float>& xyz, const std::vector<uint8_t>& faceSkin,
    int w,int h,const CancelCheck& cancel) {
    std::vector<float> out(static_cast<size_t>(w)*h), soft(out.size());
    const auto b=bounds(xyz);
    const float fw=std::max(b.x1-b.x0,.02f), fh=std::max(b.y1-b.y0,.02f);
    const float chinX=xyz[152*3], chinY=xyz[152*3+1];
    float xs[36];
    for (int y=0;y<h;++y) {
        check(cancel); const float py=(y+.5f)/h; int count=0, j=35;
        for (int i=0;i<36;++i) {
            const float xi=xyz[oval[i]*3], yi=xyz[oval[i]*3+1];
            const float xj=xyz[oval[j]*3], yj=xyz[oval[j]*3+1];
            if ((yi>py)!=(yj>py)) xs[count++]=xi+(py-yi)*(xj-xi)/(yj-yi+1e-9f);
            j=i;
        }
        std::sort(xs,xs+count);
        for (int k=0;k+1<count;k+=2) {
            const int x0=std::clamp(rounded(xs[k]*w-.5f),0,w-1), x1=std::clamp(rounded(xs[k+1]*w-.5f),0,w-1);
            for (int x=x0;x<=x1;++x) out[y*w+x]=1;
        }
    }
    const float neckHalfW=fw*.95f;
    for (int y=0;y<h;++y) {
        check(cancel); const float py=(y+.5f)/h, t=(py-chinY)/fh;
        if (t<-.15f || t>1.15f) continue;
        const float v=(1.f-smooth(.55f,1.15f,t))*smooth(-.15f,0,t);
        if (v<=.001f) continue;
        for (int x=0;x<w;++x) {
            const float px=(x+.5f)/w, hw=1.f-smooth(.65f,1.10f,std::abs(px-chinX)/neckHalfW);
            out[y*w+x]=std::max(out[y*w+x],v*hw);
        }
    }
    const int x0=std::clamp(static_cast<int>((b.x0-fw*.08f)*w),0,w-1);
    const int x1=std::clamp(static_cast<int>((b.x1+fw*.08f)*w),0,w-1);
    const int y0=std::clamp(static_cast<int>((b.y0-fh*.30f)*h),0,h-1);
    const int y1=std::clamp(static_cast<int>((b.y1+fh*.03f)*h),0,h-1);
    for (int y=y0;y<=y1;++y) {
        check(cancel);
        for (int x=x0;x<=x1;++x) if (faceSkin[y*w+x]) out[y*w+x]=1;
    }
    box(out,soft,std::max(1,rounded(fw*w*.02f)),w,h,cancel);
    return soft;
}
template<class F> void neighbors(int i,int w,int h,F&& fn) {
    const int x=i%w,y=i/w;
    if (x>0) fn(i-1);
    if (x<w-1) fn(i+1);
    if (y>0) fn(i-w);
    if (y<h-1) fn(i+w);
}
void grow(std::vector<float>& mask,const std::vector<uint32_t>& pixels,const std::vector<uint8_t>& gate,
    int depth,int w,int h,const CancelCheck& cancel) {
    const int n=w*h; std::vector<float> lum(n);
    for (int i=0;i<n;++i) {
        const auto c=pixels[i];
        lum[i]=(.299f*((c>>16)&255)+.587f*((c>>8)&255)+.114f*(c&255))/255.f;
    }
    std::vector<uint8_t> raw(n),edge(n),visited(n);
    const float threshold=.18f*.18f;
    for (int y=1;y<h-1;++y) {
        check(cancel);
        for (int x=1;x<w-1;++x) {
            const int i=y*w+x; const float gx=lum[i+1]-lum[i-1],gy=lum[i+w]-lum[i-w];
            if (gx*gx+gy*gy>threshold) raw[i]=1;
        }
    }
    for (int y=0;y<h;++y) {
        check(cancel);
        for (int x=0;x<w;++x) if (raw[y*w+x]) {
            for (int dy=-1;dy<=1;++dy) for (int dx=-1;dx<=1;++dx) {
                const int yy=y+dy,xx=x+dx;
                if (yy>=0 && yy<h && xx>=0 && xx<w) edge[yy*w+xx]=1;
            }
        }
    }
    std::vector<int> dist(n),queue(n); int head=0,tail=0;
    for (int i=0;i<n;++i) if (mask[i]>.5f && gate[i]) { visited[i]=1; queue[tail++]=i; }
    while (head<tail) {
        if ((head&4095)==0) check(cancel);
        const int i=queue[head++],d=dist[i];
        if (d>=depth) continue;
        neighbors(i,w,h,[&](int j) {
            if (!visited[j] && gate[j] && !edge[j]) { visited[j]=1; dist[j]=d+1; queue[tail++]=j; }
        });
    }
    for (int i=0;i<n;++i) mask[i]=visited[i]?1.f:0.f;
}
void morph(const std::vector<float>& src,std::vector<float>& dst,int r,int w,int h,bool vertical,bool dilate,const CancelCheck& cancel) {
    const int length=vertical?h:w,lines=vertical?w:h;
    std::vector<int> deque(length);
    auto better=[&](float a,float b) { return dilate?a>=b:a<=b; };
    for (int line=0;line<lines;++line) {
        check(cancel); int head=0,tail=0;
        auto index=[&](int p) { return vertical?p*w+line:line*w+p; };
        for (int i=0;i<std::min(r+1,length);++i) {
            while (tail>head && better(src[index(i)],src[index(deque[tail-1])])) --tail;
            deque[tail++]=i;
        }
        for (int p=0;p<length;++p) {
            while (head<tail && deque[head]<p-r) ++head;
            dst[index(p)]=src[index(deque[head])];
            const int add=p+r+1;
            if (add<length) {
                while (tail>head && better(src[index(add)],src[index(deque[tail-1])])) --tail;
                deque[tail++]=add;
            }
        }
    }
}
std::vector<uint8_t> exterior(const std::vector<float>& mask,int w,int h,const CancelCheck& cancel) {
    std::vector<uint8_t> outside(mask.size()); std::vector<int> q(mask.size()); int head=0,tail=0;
    auto seed=[&](int i) { if (!outside[i] && mask[i]<.5f) { outside[i]=1; q[tail++]=i; } };
    for (int x=0;x<w;++x) { seed(x); seed((h-1)*w+x); }
    for (int y=0;y<h;++y) { seed(y*w); seed(y*w+w-1); }
    while (head<tail) {
        if ((head&4095)==0) check(cancel);
        neighbors(q[head++],w,h,seed);
    }
    return outside;
}
void holes(std::vector<float>& mask,int maxArea,int w,int h,const CancelCheck& cancel) {
    const auto outside=exterior(mask,w,h,cancel);
    std::vector<uint8_t> visited(mask.size()); std::vector<int> comp(mask.size());
    const int n=w*h;
    for (int start=0;start<n;++start) {
        if ((start&4095)==0) check(cancel);
        if (mask[start]>=.5f || outside[start] || visited[start]) continue;
        int head=0,tail=0; comp[tail++]=start; visited[start]=1;
        while (head<tail) {
            if ((head&4095)==0) check(cancel);
            neighbors(comp[head++],w,h,[&](int j) {
                if (!visited[j] && !outside[j] && mask[j]<.5f) { visited[j]=1; comp[tail++]=j; }
            });
        }
        if (tail>=1 && tail<=maxArea) for (int k=0;k<tail;++k) mask[comp[k]]=1;
    }
}
void ramp(std::vector<float>& mask,int expand,int w,int h,const CancelCheck& cancel) {
    const int n=w*h; const auto outside=exterior(mask,w,h,cancel);
    std::vector<float> distance(n);
    for (int i=0;i<n;++i) distance[i]=mask[i]>=.5f?0.f:1e9f;
    constexpr float diagonal=1.4142135f;
    for (int y=0;y<h;++y) {
        check(cancel);
        for (int x=0;x<w;++x) {
            const int i=y*w+x; if (distance[i]==0) continue; float d=distance[i];
            if (x>0) d=std::min(d,distance[i-1]+1.f);
            if (y>0) {
                d=std::min(d,distance[i-w]+1.f);
                if (x>0) d=std::min(d,distance[i-w-1]+diagonal);
                if (x<w-1) d=std::min(d,distance[i-w+1]+diagonal);
            }
            distance[i]=d;
        }
    }
    for (int y=h-1;y>=0;--y) {
        check(cancel);
        for (int x=w-1;x>=0;--x) {
            const int i=y*w+x; if (distance[i]==0) continue; float d=distance[i];
            if (x<w-1) d=std::min(d,distance[i+1]+1.f);
            if (y<h-1) {
                d=std::min(d,distance[i+w]+1.f);
                if (x<w-1) d=std::min(d,distance[i+w+1]+diagonal);
                if (x>0) d=std::min(d,distance[i+w-1]+diagonal);
            }
            distance[i]=d;
        }
    }
    for (int i=0;i<n;++i) {
        if (mask[i]>=.5f) mask[i]=1;
        else if (!outside[i]) mask[i]=0;
        else { const float t=1.f-distance[i]/expand; mask[i]=t<=0?0.f:t*t*(3.f-2.f*t); }
    }
}
}
std::pair<int,int> skinMaskSize(int width,int height) {
    if (width<32 || height<32 || width>32768 || height>32768) throw std::invalid_argument("SKIN_MASK_PIXELS_UNSUPPORTED");
    const double scale=std::min(1.,2048./std::max(width,height));
    return {std::max(32,static_cast<int>(std::floor(width*scale+.5))),std::max(32,static_cast<int>(std::floor(height*scale+.5)))};
}
int64_t skinMaskRequiredBytes(int width,int height) {
    const auto [w,h]=skinMaskSize(width,height);
    return int64_t(w)*h*48+2*1024*1024;
}
std::vector<float> buildSkinMask(const std::vector<uint32_t>& pixels,int w,int h,const std::vector<float>& xyz,
    const std::vector<uint8_t>& classes,int cw,int ch,const CancelCheck& cancel) {
    if (w<32 || h<32 || w>2048 || h>2048 || pixels.size()!=size_t(w)*h || xyz.size()!=478*3 ||
        cw<=0 || ch<=0 || cw>512 || ch>512 || classes.size()!=size_t(cw)*ch)
        throw std::invalid_argument("Invalid native skin mask packet");
    for (float v:xyz) if (!std::isfinite(v) || std::abs(v)>16) throw std::invalid_argument("Invalid skin mask landmark");
    for (uint8_t v:classes) if (v>5) throw std::invalid_argument("Invalid skin mask category");
    check(cancel); const int n=w*h; std::vector<float> skin(n); std::vector<uint8_t> face(n),gate(n);
    for (int y=0;y<h;++y) {
        check(cancel); const int cy=std::min(ch-1,static_cast<int>((y+.5)*ch/h));
        for (int x=0;x<w;++x) {
            const int cx=std::min(cw-1,static_cast<int>((x+.5)*cw/w));
            const auto c=classes[cy*cw+cx]; skin[y*w+x]=(c==2 || c==3)?1.f:0.f; face[y*w+x]=c==3;
        }
    }
    const auto weights=weight(xyz,face,w,h,cancel);
    for (int i=0;i<n;++i) { gate[i]=weights[i]>.02f; if (!gate[i]) skin[i]=0; }
    const auto b=bounds(xyz); const float fw=std::max(b.x1-b.x0,.02f)*w,fh=std::max(b.y1-b.y0,.02f)*h;
    const int r=std::clamp(rounded(fw*.03f),4,24),maxArea=std::clamp(rounded(fw*fh*.0025f),40,3000);
    grow(skin,pixels,gate,std::clamp(rounded(fw*.10f),8,80),w,h,cancel);
    { std::vector<float> a(n),b2(n);
        morph(skin,a,r,w,h,false,true,cancel); morph(a,b2,r,w,h,true,true,cancel);
        morph(b2,a,r,w,h,false,false,cancel); morph(a,skin,r,w,h,true,false,cancel);
    }
    holes(skin,maxArea,w,h,cancel); ramp(skin,std::max(2,r*2),w,h,cancel);
    for (int i=0;i<n;++i) {
        const float value=skin[i]*weights[i];
        if (!std::isfinite(value)) throw std::runtime_error("SKIN_MASK_NONFINITE");
        skin[i]=std::clamp(value,0.f,1.f);
    }
    check(cancel); return skin;
}
}
