#include "libraw/libraw.h"
#include <jni.h>
#include "photo_jpeg.h"
#include "pb_log.h"
#include <unistd.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <memory>
#include <vector>
#include <string>
#include <stdexcept>
#include <cstdio>
#include <cstring>
using namespace std;
namespace {
using File=unique_ptr<FILE,decltype(&fclose)>;
using Plane=vector<unsigned short>;
constexpr int W=9600,H=6376;
void check(bool b,const char* msg="缓存或成片写入失败"){if(!b)throw runtime_error(msg);}
struct Offset{float x=0,y=0;};
struct Frame{
 File f{nullptr,fclose};
 Offset d;
 float gain=1;
 Plane buf;
};
string str(JNIEnv* e,jstring s){
 const char* p=e->GetStringUTFChars(s,nullptr);
 check(p,"路径无效");string v(p);e->ReleaseStringUTFChars(s,p);return v;
}
constexpr int P=384;
using Patch=vector<float>;
Patch patch(const unsigned short* src,int x,int y,const float* wb){
 Patch a(P*P),b(P*P);
 for(int j=0;j<P;j++)for(int i=0;i<P;i++)
  a[j*P+i]=(src[(y+j-P/2)*W+x+i-P/2]-512)*wb[(i&1)+(j&1)];
 for(int pass=0;pass<2;pass++)for(int step:{1,P}){
  for(int k=2*step;k<P*P-2*step;k++)
   b[k]=(a[k-2*step]+4*a[k-step]+6*a[k]+4*a[k+step]+a[k+2*step])/16;
  a.swap(b);
 }
 return a;
}
Offset fit(const Patch& a,const Patch& b,float& gain){
 double sa=0,sb=0;
 for(int k=10*P;k<(P-10)*P;k++){sa+=a[k];sb+=b[k];}
 gain=clamp(float(sa/max(1.,sb)),.95f,1.05f);
 Offset d;
 for(int t=0;t<9;t++){
  int dx=floor(d.x),dy=floor(d.y);float fx=d.x-dx,fy=d.y-dy;
  double xx=1,xy=0,yy=1,ex=0,ey=0;
  for(int j=14;j<P-14;j+=2)for(int i=14;i<P-14;i+=2){
   int k=j*P+i,l=k+dy*P+dx;
   float v=(1-fy)*((1-fx)*b[l]+fx*b[l+1])+fy*((1-fx)*b[l+P]+fx*b[l+P+1]);
   float x=(a[k+1]-a[k-1])*.5f,y=(a[k+P]-a[k-P])*.5f,e=a[k]-v*gain;
   xx+=x*x;xy+=x*y;yy+=y*y;ex+=x*e;ey+=y*e;
  }
  double det=xx*yy-xy*xy;
  d.x=clamp(float(d.x+(yy*ex-xy*ey)/det),-3.f,3.f);
  d.y=clamp(float(d.y+(xx*ey-xy*ex)/det),-3.f,3.f);
 }
 return d;
}
float median(array<float,5> v){sort(v.begin(),v.end());return v[2];}
template<int N> void solve(double (&m)[N][N+1]){
 for(int i=0;i<N;i++){
  int p=i;for(int j=i+1;j<N;j++)if(abs(m[j][i])>abs(m[p][i]))p=j;
  swap(m[i],m[p]);double s=m[i][i];check(abs(s)>1e-10,"配准失败，请检查帧组");
  for(int j=i;j<=N;j++)m[i][j]/=s;
  for(int k=0;k<N;k++)if(k!=i){
   double f=m[k][i];for(int j=i;j<=N;j++)m[k][j]-=m[i][j]*f;
  }
 }
}
struct Tap{int frame,x,y;float weight;};
using Kernel=vector<Tap>;
Kernel kernel(vector<Frame>& frames,int x,int y,int ch){
 Kernel taps;
 if(frames.size()==4){
  for(int i=0;i<4;i++){
   int u=x+lround(frames[i].d.x),v=y+lround(frames[i].d.y);
   if((u&1)+(v&1)==ch)taps.push_back({i,u,v,frames[i].gain*(ch==1?.5f:1.f)});
  }
  check(taps.size()==(ch==1?2:1),"4 张未覆盖完整的整像素位移");
  return taps;
 }
 double m[6][7]={};vector<array<double,6>> basis;
 for(int i=0;i<16;i++)for(int sx=0;sx<=1;sx++){
  int sy=ch-sx;if(sy<0||sy>1)continue;
  double a=x*.5+frames[i].d.x,b=y*.5+frames[i].d.y;
  int u=2*round((a-sx)/2)+sx,v=2*round((b-sy)/2)+sy;
  a=u-a;b=v-b;double r=a*a+b*b;if(r>=1.19)continue;
  double w=exp(-r/(2*.42*.42));
  array<double,6> z{1,a,b,a*a,b*b,a*b};basis.push_back(z);
  for(int j=0;j<6;j++)for(int k=0;k<6;k++)m[j][k]+=w*z[j]*z[k];
  taps.push_back({i,u,v,float(frames[i].gain*w)});
 }
 for(int i=1;i<6;i++)m[i][i]+=i<3?.002:.017;
 m[0][6]=1;solve(m);
 for(int i=0;i<taps.size();i++){
  double v=0;for(int j=0;j<6;j++)v+=m[j][6]*basis[i][j];
  taps[i].weight*=v;
 }
 return taps;
}
struct RGB{float c[3];};
struct Axis{
 int pos;float w[4];
 explicit Axis(float x){
  pos=int(floor(x));float t=x-pos;
  w[0]=-.75f*t*(1-t)*(1-t);w[3]=-.75f*t*t*(1-t);
  w[1]=1+t*t*(1.25f*t-2.25f);w[2]=1-w[0]-w[1]-w[3];
 }
};
void run(JNIEnv* env,jobjectArray paths,string dest,jobject callback){
 int n=env->GetArrayLength(paths);
 check((n==4||n==16)&&libraw_versionNumber()==LIBRAW_VERSION,"请选择完整的 4 或 16 张 ARW");
 auto method=env->GetMethodID(env->GetObjectClass(callback),"current","()Z");
 auto poll=[&]{check(method&&env->CallBooleanMethod(callback,method),"已取消");};
 vector<Frame> frames(n);long long group=-1;
 float color[3][3],wb[3];array<Patch,5> refs;
 const int centers[][2]={{3850,1450},{2980,3400},{4000,4100},{5380,3600},{7350,2670}};
 for(int i=0;i<n;i++){
  poll();
  auto path=str(env,(jstring)env->GetObjectArrayElement(paths,i));
  unique_ptr<libraw_data_t,decltype(&libraw_close)> r(libraw_init(0),libraw_close);
  check(r&&libraw_open_file(r.get(),path.c_str())==0,"无法打开 ARW，请先导入本地项目");
  auto& sony=r->makernotes.sony;
  int id=sony.numInPixelShiftGroup-1;
  long long key=(static_cast<long long>(sony.PixelShiftGroupPrefix)<<32)|sony.PixelShiftGroupID;
  PB_LOGI("SonyShift","%s %d/%d group=%lld",r->idata.model,id+1,sony.nShotsInPixelShiftGroup,key);
  if(!i)group=key;
  check(id>=0&&id<n&&sony.nShotsInPixelShiftGroup==n&&key==group&&!frames[id].f,"请选择同一组完整的 4 或 16 张索尼像素位移原片");
  check(!strcmp(r->idata.model,"ILCE-7RM4")&&r->sizes.raw_width==W&&r->sizes.raw_height==H,"目前仅支持 A7R IV 全幅 ARW");
  check(libraw_unpack(r.get())==0&&r->rawdata.raw_image&&r->sizes.raw_pitch==2*W&&libraw_COLOR(r.get(),0,0)==0&&libraw_COLOR(r.get(),1,1)==2,"无法解码 RGGB 原始数据");
  auto src=r->rawdata.raw_image;
  if(!i){
   const double xyz[3][3]={{.4124564,.3575761,.1804375},{.2126729,.7151522,.072175},{.0193339,.119192,.9503041}};
   for(int c=0;c<3;c++){
    wb[c]=r->color.cam_mul[c]/r->color.cam_mul[1];
    check(wb[c]>0&&wb[c]<10,"无法读取白平衡");
   }
   for(int col=0;col<3;col++){
    double a[3][4]={};
    for(int j=0;j<3;j++){
     for(int k=0;k<3;k++)for(int l=0;l<3;l++)a[j][k]+=r->color.cam_xyz[j][l]*xyz[l][k];
     if(j==col)a[j][3]=(a[j][0]+a[j][1]+a[j][2])*wb[j]/15871;
    }
    solve(a);for(int j=0;j<3;j++)color[j][col]=a[j][3];
   }
  }
  string name=dest+".XXXXXX";int fd=mkstemp(name.data());check(fd>=0);unlink(name.c_str());
  auto& f=frames[id];f.f.reset(fdopen(fd,"w+b"));if(!f.f){close(fd);check(false);}
  check(fwrite(src,2,W*H,f.f.get())==W*H);
 }
 for(int j=-1;j<n;j++){
  if(j==3)continue;
  poll();auto& frame=frames[j<0?3:j];array<float,5> xs,ys,gs;
  frame.buf.resize(W*P);
  for(int k=0;k<5;k++){
   check(!fseek(frame.f.get(),2L*W*(centers[k][1]-P/2),SEEK_SET));
   check(fread(frame.buf.data(),2,W*P,frame.f.get())==W*P);
   auto a=patch(frame.buf.data(),centers[k][0],P/2,wb);
   if(j<0){refs[k]=move(a);continue;}
   auto d=fit(refs[k],a,gs[k]);xs[k]=d.x;ys[k]=d.y;
  }
  if(j<0)continue;
  frame.d={median(xs),median(ys)};frame.gain=median(gs);
  PB_LOGI("SonyShift","%d: %.3f %.3f gain %.4f",j+1,frame.d.x,frame.d.y,frame.gain);
  check(abs(frame.d.x)<2.5&&abs(frame.d.y)<2.5,"位移过大，请检查三脚架或场景运动");
  if(n==4)check(abs(frame.d.x-round(frame.d.x))<.32&&abs(frame.d.y-round(frame.d.y))<.32,"整像素配准不稳定");
 }
 int s=n==16?2:1,period=s*2,width=9504*s,tw=9528*s,th=120*s;
 Kernel kernels[4][4][3];
 for(int y=0;y<period;y++)for(int x=0;x<period;x++)for(int c=0;c<3;c++)
  kernels[y][x][c]=kernel(frames,x,y,c);
 vector<RGB> pixels(tw*th),line(width);
 vector<float> lum(tw*th),tmp(tw*th);
 vector<Axis> xx;for(int x=0;x<width;x++)xx.emplace_back((x+36.186f*s)/1.0007816f-32*s);
 vector<unsigned short> lut(65536);
 for(int i=0;i<65536;i++){double t=i/65535.;lut[i]=lround(65535*(t<=.0031308?12.92*t:1.055*pow(t,1/2.4)-.055));}
 float gauss[6],sum=0;for(int i=0;i<=5;i++){gauss[i]=exp(-.5*i*i/(s==2?1.96:.7225));sum+=gauss[i]*(i?2:1);}
 for(float& v:gauss)v/=sum;
 File output(fopen(dest.c_str(),"wb"),fclose);
 PhotoJpeg jpg;
 check(jpg.start(output.get(),width,6336*s));
 vector<unsigned char> row(3*width);
 for(int y0=0;y0<6336;y0+=96){
  poll();
  for(auto& f:frames){
   f.buf.resize(W*132);check(!fseek(f.f.get(),2L*W*(y0+2),SEEK_SET));
   check(fread(f.buf.data(),2,W*132,f.f.get())==W*132);
  }
  for(int y=0;y<th;y++){
   RGB* dst=pixels.data()+y*tw;
   fill(dst,dst+tw,RGB{});
   for(int x=0;x<period;x++)for(int c=0;c<3;c++)for(auto tap:kernels[y%period][x][c]){
    auto p=frames[tap.frame].buf.data()+(6+2*(y/period)+tap.y)*W+32+tap.x;
    for(int a=x;a<tw;a+=period,p+=2)dst[a].c[c]+=(int(*p)-512)*tap.weight;
   }
  }
  if(n==4){
   auto base=pixels;
   for(int y=1;y<th-1;y++)for(int x=1;x<tw-1;x++){
    int k=y*tw+x;
    for(int c=0;c<3;c++)for(auto tap:kernels[y%2][x%2][c]){
     auto d=frames[tap.frame].d;
     pixels[k].c[c]+=(c==1?.25f:.5f)*((d.x-round(d.x))*(base[k+1].c[c]-base[k-1].c[c])+(d.y-round(d.y))*(base[k+tw].c[c]-base[k-tw].c[c]));
    }
   }
  }
  for(int k=0;k<tw*th;k++){
   auto a=pixels[k];auto& b=pixels[k];
   for(int c=0;c<3;c++)b.c[c]=max(0.f,color[c][0]*a.c[0]+color[c][1]*a.c[1]+color[c][2]*a.c[2]);
   lum[k]=.2126f*b.c[0]+.7152f*b.c[1]+.0722f*b.c[2];
  }
  for(int k=5;k<tw*th-5;k++){
   float b=lum[k]*gauss[0];for(int i=1;i<=5;i++)b+=(lum[k-i]+lum[k+i])*gauss[i];tmp[k]=b;
  }
  for(int k=5*tw;k<(th-5)*tw;k++){
   float b=tmp[k]*gauss[0];for(int i=1;i<=5;i++)b+=(tmp[k-i*tw]+tmp[k+i*tw])*gauss[i];
   float e=lum[k]-b,g=clamp(e/(b+.01f),-.16f,.16f)*min(1.f,abs(e)/(.002f+.012f*b));
   for(float& v:pixels[k].c)v=clamp(v*((1+.68f*g)*1.64f/(1+.69f*lum[k])),0.f,1.f);
  }
  for(int y=0;y<96*s;y++){
   Axis yy((y0*s+y+2.54f*s)/1.0007816f-(y0-12)*s);
   for(int x=0;x<width;x++){
    auto ax=xx[x];RGB a{};
    for(int j=0;j<4;j++)for(int i=0;i<4;i++){
     auto& v=pixels[(yy.pos+j-1)*tw+ax.pos+i-1];
     for(int c=0;c<3;c++)a.c[c]+=v.c[c]*(yy.w[j]*ax.w[i]);
    }
    for(int c=0;c<3;c++){
     int v=lut[int(clamp(a.c[c],0.f,1.f)*65535+.5f)];
     row[3*x+c]=(v+128)/257;
    }
   }
   check(jpg.row(row.data()));

  }
  if(y0%960==0)PB_LOGI("SonyShift","rows %d",y0);
 }
 check(jpg.finish());
}
}
extern "C" JNIEXPORT void JNICALL Java_com_photobridge_engine_raw_SonyShift_merge(
 JNIEnv* e,jobject,jobjectArray paths,jstring dest,jobject callback){
 try{run(e,paths,str(e,dest),callback);}
 catch(const exception& ex){if(!e->ExceptionCheck())e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),ex.what());}
}
