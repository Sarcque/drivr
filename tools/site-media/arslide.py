import sys, subprocess
from PIL import Image, ImageDraw
import os
D=os.path.join(os.path.dirname(os.path.abspath(__file__)),'../../android/app/src/test/snapshots/images/')
names=['app.drivr.ar_ArDriveScreenshotTest_turn_ahead.png','app.drivr.ar_ArDriveScreenshotTest_turn_boards_appearing.png','app.drivr.ar_ArDriveScreenshotTest_turn_boards_lighting_up.png','app.drivr.ar_ArDriveScreenshotTest_turn_close.png']
H=640; W=int(450*H/1000)
phones=[]
for n in names:
    im=Image.open(D+n).convert('RGB').resize((W,H), Image.LANCZOS)
    m=Image.new('L',(W,H),0); ImageDraw.Draw(m).rounded_rectangle((0,0,W-1,H-1),radius=22,fill=255)
    phones.append((im,m))
gap=(1280-4*W)//5
fps=30; dur=float(sys.argv[2]); out=sys.argv[1]
p=subprocess.Popen(['ffmpeg','-y','-loglevel','error','-f','rawvideo','-pix_fmt','rgb24','-s','1280x720','-r',str(fps),'-i','-','-c:v','libx264','-crf','22','-pix_fmt','yuv420p','-an',out],stdin=subprocess.PIPE)
for f in range(int(dur*fps)):
    t=f/fps
    fr=Image.new('RGB',(1280,720),(14,17,20))
    for i,(im,m) in enumerate(phones):
        a=max(0,min(1,(t-0.3-i*1.6)/0.5))
        if a<=0: continue
        x=gap+i*(W+gap); y=40+int((1-a)*24)
        mm=m.point(lambda v:int(v*a))
        fr.paste(im,(x,y),mm)
    p.stdin.write(fr.tobytes())
p.stdin.close(); p.wait()
