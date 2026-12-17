from PIL import Image, ImageDraw
import os
S=4; W=1024*S
BG=(216,187,174,255); WHITE=(255,255,255,255); PINK=(244,143,164,255); DARK=(96,58,48,255); BLUSH=(246,170,180,255)
def sc(v): return int(v*S)
def draw_icon(transparent=False):
    im=Image.new('RGBA',(W,W),(0,0,0,0) if transparent else BG)
    d=ImageDraw.Draw(im)
    # ears (behind envelope)
    for cx,flip in [(315,1),(709,-1)]:
        # outer ear triangle rounded via polygon + circles
        pts=[(sc(cx-120*flip),sc(400)),(sc(cx-95*flip),sc(175)),(sc(cx+120*flip),sc(365))]
        d.polygon(pts,fill=WHITE)
        d.line([pts[0],pts[1],pts[2]],fill=WHITE,width=sc(58),joint='curve')
        for pt in pts: d.ellipse([pt[0]-sc(29),pt[1]-sc(29),pt[0]+sc(29),pt[1]+sc(29)],fill=WHITE)
        # inner ear pink
        pts2=[(sc(cx-68*flip),sc(365)),(sc(cx-58*flip),sc(245)),(sc(cx+55*flip),sc(345))]
        d.polygon(pts2,fill=PINK)
    # envelope body fill beige slightly lighter? keep bg fill so white outline pops; for adaptive fg fill beige
    d.rounded_rectangle([sc(165),sc(345),sc(859),sc(715)],radius=sc(105),fill=BG,outline=WHITE,width=sc(58))
    # flap V
    d.line([sc(215),sc(385),sc(512),sc(590),sc(809),sc(385)],fill=WHITE,width=sc(48),joint='curve')
    # lower diagonals
    d.line([sc(215),sc(675),sc(405),sc(520)],fill=WHITE,width=sc(42))
    d.line([sc(809),sc(675),sc(619),sc(520)],fill=WHITE,width=sc(42))
    # blush kawaii
    d.ellipse([sc(300),sc(575),sc(405),sc(635)],fill=BLUSH)
    d.ellipse([sc(619),sc(575),sc(724),sc(635)],fill=BLUSH)
    # muzzle white oval center
    d.ellipse([sc(372),sc(495),sc(652),sc(680)],fill=WHITE)
    # nose pink
    d.ellipse([sc(465),sc(528),sc(559),sc(590)],fill=PINK)
    # mouth omega: two arcs
    d.arc([sc(432),sc(565),sc(512),sc(640)],start=15,end=165,fill=DARK,width=sc(18))
    d.arc([sc(512),sc(565),sc(592),sc(640)],start=15,end=165,fill=DARK,width=sc(18))
    d.line([sc(512),sc(582),sc(512),sc(600)],fill=DARK,width=sc(16))
    # whiskers
    for y,dy in [(560,-30),(600,0),(640,30)]:
        for x1,x2 in [(375,225),(649,799)]:
            d.line([sc(x1),sc(y),sc(x2),sc(y+dy)],fill=DARK,width=sc(26))
            for ex,ey in [(x1,y),(x2,y+dy)]:
                d.ellipse([sc(ex-13),sc(ey-13),sc(ex+13),sc(ey+13)],fill=DARK)
    return im.resize((1024,1024),Image.LANCZOS)

base='/home/hatch/workspace/mail-dpad'
icon=draw_icon()
os.makedirs(f'{base}/app/src/main/res/mipmap-anydpi-v26',exist_ok=True)
os.makedirs(f'{base}/app/src/main/res/values',exist_ok=True)
icon.save('/tmp/icon1024.png')
# legacy densities
for name,size in [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]:
    p=f'{base}/app/src/main/res/mipmap-{name}'; os.makedirs(p,exist_ok=True)
    icon.resize((size,size),Image.LANCZOS).save(f'{p}/ic_launcher.png')
    icon.resize((size,size),Image.LANCZOS).save(f'{p}/ic_launcher_round.png')
# adaptive foreground: scale content into safe zone (66% center) on transparent 432
fg=draw_icon(transparent=True)
canvas=Image.new('RGBA',(432,432),(0,0,0,0))
inner=fg.resize((300,300),Image.LANCZOS)
canvas.alpha_composite(inner,(66,66))
for name,size in [('mdpi',108),('hdpi',162),('xhdpi',216),('xxhdpi',324),('xxxhdpi',432)]:
    p=f'{base}/app/src/main/res/mipmap-{name}'
    canvas.resize((size,size),Image.LANCZOS).save(f'{p}/ic_launcher_foreground.png')
# preview large + small
prev=Image.new('RGB',(1024,640),(40,40,40))
prev.paste(icon.resize((512,512)),(40,64))
for i,sz in enumerate([192,96,48]):
    prev.paste(icon.resize((sz,sz)),(620,80+i*200))
prev.save(f'{base}/files/Mail-Dpad-1.1.2-icone-apercu.png')
print('ok')
