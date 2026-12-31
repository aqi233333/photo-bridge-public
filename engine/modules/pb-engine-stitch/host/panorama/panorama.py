from pathlib import Path
import cv2 as cv, numpy as np, sys
out=Path(sys.argv[2]) if len(sys.argv)>2 else Path('.')
out.mkdir(exist_ok=True)
cv.setNumThreads(6)
def features(a):
 g=cv.cvtColor(cv.resize(a,None,fx=.4,fy=.4,interpolation=cv.INTER_AREA),cv.COLOR_BGR2GRAY)
 k,d=cv.SIFT_create(nfeatures=6500,contrastThreshold=.012).detectAndCompute(g,None)
 return np.array([p.pt for p in k])/.4,np.sqrt(d/(d.sum(1,keepdims=True)+1e-7))
def matches(a,b):
 m=cv.BFMatcher().knnMatch(a[1],b[1],k=2)
 pairs=np.array([(i.queryIdx,i.trainIdx) for i,j in m if i.distance<.73*j.distance])
 p=a[0][pairs[:,0]];q=b[0][pairs[:,1]]
 M,mask=cv.estimateAffinePartial2D(p,q,ransacReprojThreshold=130)
 ok=mask.ravel()>0
 return p[ok],q[ok]
def rot(p,q,f):
 def rays(p):
  v=np.column_stack((p-[w/2,h/2],np.full(len(p),f)))
  return v/np.linalg.norm(v,axis=1)[:,None]
 a,b=rays(p),rays(q)
 weight=np.ones(len(p))
 for t in [120,80,50,35,25,20,20]:
  u,_,vt=np.linalg.svd((a.T*weight)@b)
  R=u@vt
  err=f*np.linalg.norm(a@R-b,axis=1)
  weight=1/(1+(err/t)**2)
 return R,err
paths=sorted(Path(sys.argv[1]).glob('*.JPG'))
for name,ids in [('a',[0,1,2]),('b',[3,4,5])]:
 pics=[cv.imread(str(paths[i])) for i in ids]
 h,w=pics[0].shape[:2]
 ft=[features(a) for a in pics]
 constraints=[]; offsets=[]
 for i,j in [(0,1),(0,2),(1,2)]:
  try:p,q=matches(ft[i],ft[j])
  except (IndexError,cv.error,TypeError,AttributeError):continue
  if len(p)<12:continue
  row=np.zeros(3);row[j]=1;row[i]=-1
  constraints.append(row);offsets.append(np.median(p[:,0]-q[:,0]))
 if len(offsets)<2:raise ValueError("Insufficient overlap")
 order=np.argsort(np.linalg.lstsq(constraints,offsets,rcond=None)[0])
 print([paths[ids[i]].stem for i in order])
 pics=[pics[i] for i in order];ft=[ft[i] for i in order]
 pairs=[matches(ft[i],ft[1]) for i in [0,2]]

 f=min(range(3300,5300,100),key=lambda fl:sum(np.median(rot(p,q,fl)[1]) for p,q in pairs)+abs(fl-3900)*.004)
 K=np.float32([[f,0,w/2],[0,f,h/2],[0,0,1]])
 warper=cv.PyRotationWarper('cylindrical',float(f))
 R=[rot(p,q,f)[0].T.astype('f') for p,q in pairs]
 R.insert(1,np.eye(3,dtype='f'))
 corners=[];ims=[];masks=[]
 for pic,r in zip(pics,R):
  corner,im=warper.warp(pic,K,r,cv.INTER_LINEAR,cv.BORDER_REFLECT)
  _,m=warper.warp(np.full((h,w),255,'uint8'),K,r,cv.INTER_NEAREST,cv.BORDER_CONSTANT)
  corners.append(corner);ims.append(im);masks.append(m)
 print(name,f,corners)
 scale=5
 cs=[(round(x/scale),round(y/scale)) for x,y in corners]
 def small(a):return cv.resize(a,None,fx=1/scale,fy=1/scale,interpolation=cv.INTER_AREA)
 low=list(map(small,ims));ms=[cv.threshold(small(m),250,255,cv.THRESH_BINARY)[1] for m in masks]
 comp=cv.detail_BlocksGainCompensator(64,64)
 comp.feed(cs,low,ms)
 for i in range(3):
  comp.apply(i,cs[i],low[i],ms[i])
  comp.apply(i,corners[i],ims[i],masks[i])
 cut=cv.detail_GraphCutSeamFinder('COST_COLOR_GRAD')
 chosen=cut.find([im.astype('f') for im in low],cs,ms)
 blender=cv.detail_MultiBandBlender(0,7)
 x0=min(x for x,y in corners);y0=min(y for x,y in corners)
 W=max(x+im.shape[1] for (x,y),im in zip(corners,ims))-x0
 H=max(y+im.shape[0] for (x,y),im in zip(corners,ims))-y0
 blender.prepare((x0,y0,W,H))
 for im,m,corner,sel in zip(ims,masks,corners,chosen):
  seam=cv.resize(cv.dilate(sel.get(),np.ones((3,3),'uint8')),m.shape[::-1])
  blender.feed(im.astype('int16'),seam&m,corner)
 result,mask=blender.blend(None,None)
 result=np.clip(result,0,255).astype('uint8')
 coverage=np.zeros((H,W),np.uint8)
 for im,m,(x,y) in zip(ims,masks,corners):
  x-=x0;y-=y0
  region=np.s_[y:y+m.shape[0],x:x+m.shape[1]]
  missing=(m>0)&(mask[region]==0)
  result[region][missing]=im[missing]
  mask[region][missing]=255
  coverage[region]|=m
 assert not np.any((coverage>0)&(mask==0))
 result[coverage==0]=0
 print('canvas',W,H,'covered',np.count_nonzero(coverage))
 for suffix,img in [('',result),('-preview',cv.resize(result,(1100,round(1100*H/W)),interpolation=cv.INTER_AREA))]:
  dest=out/('panorama-'+name+'-full'+suffix+'.jpg')
  if not cv.imwrite(str(dest),img,[cv.IMWRITE_JPEG_QUALITY,97,cv.IMWRITE_JPEG_SAMPLING_FACTOR,cv.IMWRITE_JPEG_SAMPLING_FACTOR_444]):raise IOError(dest)
  decoded=cv.imread(str(dest))
  assert decoded.shape==img.shape
  if not suffix:
   border=cv.dilate(coverage,np.ones((17,17),'uint8'))==0
   print('black background max',decoded[border].max())
 del result,blender,ims,pics
