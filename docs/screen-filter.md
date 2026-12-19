# SCREEN mode: tuning notes

NyxScan SCREEN mode turns a phone photo of a projected slide, TV or monitor
into a clean, straight, readable page. It was tuned on real photos from a
wound-care course (Dec 2026), with CamScanner output of the same talk as the
quality target.

- `ScreenDetector.kt` finds the screen (stage 1: bright blob; stage 2: the lit
  picture inside an unlit projector screen, used only when clearly smaller and clean).
- `ScreenPixels.kt` fixes light and colour (cubic background fit per channel,
  levels, +30% colour, white paper, unsharp mask).
- `SmartPixels` hands any landscape page (width ≥ 1.25 × height) to `ScreenPixels`.

The Python twins below are the reference the Kotlin follows.

## Detector twin
```python
import cv2,numpy as np,glob,sys
def order(p):
    s=p.sum(1); d=np.diff(p,axis=1)[:,0]
    return np.array([p[np.argmin(s)],p[np.argmin(d)],p[np.argmax(s)],p[np.argmax(d)]],np.float32)
def find_screen(im):
    h,w=im.shape[:2]; sc=800/max(h,w); sm=cv2.resize(im,None,fx=sc,fy=sc,interpolation=cv2.INTER_AREA)
    g=cv2.GaussianBlur(cv2.cvtColor(sm,cv2.COLOR_BGR2GRAY),(0,0),3)
    hi=np.percentile(g,97); t=hi*0.62
    m=(g>t).astype(np.uint8)*255
    m=cv2.morphologyEx(m,cv2.MORPH_CLOSE,np.ones((25,25),np.uint8))
    m=cv2.morphologyEx(m,cv2.MORPH_OPEN,np.ones((9,9),np.uint8))
    cs,_=cv2.findContours(m,cv2.RETR_EXTERNAL,cv2.CHAIN_APPROX_SIMPLE)
    c=max(cs,key=cv2.contourArea)
    hull=cv2.convexHull(c)
    for eps in np.linspace(0.01,0.08,15):
        ap=cv2.approxPolyDP(hull,eps*cv2.arcLength(hull,True),True)
        if len(ap)==4: break
    if len(ap)!=4: ap=cv2.boxPoints(cv2.minAreaRect(hull))
    return order(ap.reshape(-1,2).astype(np.float32)/sc), m
def warp(im,q):
    wt=np.linalg.norm(q[1]-q[0]); wb=np.linalg.norm(q[2]-q[3]); hl=np.linalg.norm(q[3]-q[0]); hr=np.linalg.norm(q[2]-q[1])
    W=int(max(wt,wb)); H=int(max(hl,hr))
    M=cv2.getPerspectiveTransform(q,np.float32([[0,0],[W,0],[W,H],[0,H]]))
    return cv2.warpPerspective(im,M,(W,H),flags=cv2.INTER_CUBIC)
if __name__=='__main__':
    outs=[]
    for f in sorted(glob.glob('*-image.jpg')):
        im=cv2.imread(f); q,m=find_screen(im)
        v=im.copy(); cv2.polylines(v,[q.astype(np.int32)],True,(0,255,0),8)
        outs.append(cv2.resize(v,(640,283)))
```

## Filter twin
```python
import cv2,numpy as np,glob
# Kotlin-friendly spec of the SCREEN filter
def terms(X,Y,deg=3): return [X**i*Y**j for i in range(deg+1) for j in range(deg+1-i)]
def screen(im):
    h,w=im.shape[:2]; s=min(1,400/max(h,w)); sw,sh=max(1,round(w*s)),max(1,round(h*s))
    small=cv2.resize(im,(sw,sh),interpolation=cv2.INTER_AREA).astype(np.float32)
    lum=small.mean(2); mx=small.max(2); mn=small.min(2); sat=(mx-mn)/np.maximum(mx,1)
    thr=np.percentile(lum,60); mask=(lum>=thr)&(sat<0.35)
    f=cv2.blur(im.astype(np.float32),(3,3))           # moire / noise
    if mask.mean()>0.15:
        ys,xs=np.nonzero(mask); step=max(1,len(xs)//6000); xs,ys=xs[::step],ys[::step]
        A=np.stack(terms(xs/max(sw-1,1)*2-1,ys/max(sh-1,1)*2-1),1)
        coefs=[]
        for c in range(3):
            v=small[ys,xs,c]; keep=np.ones(len(v),bool)
            for _ in range(4):
                co,*_=np.linalg.lstsq(A[keep],v[keep],rcond=None); keep=v>A@co-12
            coefs.append(co)
        gx,gy=np.meshgrid(np.linspace(-1,1,w),np.linspace(-1,1,h))
        B=np.stack(terms(gx,gy),-1)
        bg=np.stack([B@c for c in coefs],-1)
        out=f/np.maximum(bg,20)*250
    else:
        wb=np.percentile(f.reshape(-1,3),99,axis=0); out=f/np.maximum(wb,1)*250
    L=out.mean(2); lo=min(np.percentile(L,1.0),45)
    out=np.clip((out-lo)/(250-lo)*255,0,255)
    out=255*((out/255)**1.05)
    L=out.mean(2)[...,None]; out=np.clip(L+(out-L)*1.3,0,255)
    l=out.mean(2); sat2=(out.max(2)-out.min(2))/np.maximum(out.max(2),1)
    m=(np.clip((l-215)/25,0,1)*np.clip((0.12-sat2)/0.06,0,1))[...,None]; out=out*(1-m)+255*m
    L=out.mean(2); bl=cv2.blur(L,(5,5)); d=(0.9*(L-bl))[...,None]; out=np.clip(out+d,0,255)
    return out.astype(np.uint8)
rows=[]
for f in sorted(glob.glob('crop_*.jpg'))[:4]:
    im=cv2.imread(f); o=screen(im); W=640;H=int(W*im.shape[0]/im.shape[1]); rows.append(np.hstack([cv2.resize(im,(W,H)),cv2.resize(o,(W,H))]))
    cv2.imwrite('k_'+f,o)
w=max(x.shape[1] for x in rows); rows=[cv2.copyMakeBorder(x,0,6,0,0,cv2.BORDER_CONSTANT) for x in rows]
cv2.imwrite('look_d.jpg',np.vstack(rows[1:3]))
```
