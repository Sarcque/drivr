import subprocess
O='out/'; F='film/'
segs=[(O+'film-overview.mp4',0,4),(O+'town.en.mp4',0,9),(O+'film-ramp.mp4',0,10),(O+'junction.en.mp4',0,12),(O+'film-a2.mp4',0,6),
      (O+'traffic.en.mp4',0,10),(F+'ar.mp4',0,10),(O+'film-exit.mp4',0,12),(O+'film-arrive.mp4',0,12),(F+'end.mp4',0,3)]
inputs=[];filt=[]
for i,(f,ss,d) in enumerate(segs):
    inputs+=['-ss',str(ss),'-t',str(d),'-i',f]
    filt.append(f'[{i}:v]scale=1280:720,fps=30,setsar=1,format=yuv420p[v{i}]')
filt.append(''.join(f'[v{i}]' for i in range(len(segs)))+f'concat=n={len(segs)}:v=1:a=0[out]')
subprocess.run(['ffmpeg','-y','-loglevel','error',*inputs,'-filter_complex',';'.join(filt),'-map','[out]','-c:v','libx264','-preset','slow','-crf','27','-movflags','+faststart','-an','film/drivr-film.mp4'],check=True)
cap={'en':[(0,4,'Utrecht to Amsterdam: 40 km on a real Valhalla route, drawn with Drivr’s own map style.'),
 (4,13,'Leaving the Jaarbeurs. Every building and street comes from OpenStreetMap.'),
 (13,23,'Seven lanes, and the exit is on the right. Drivr starts early: move right now, up to 5 lanes.'),
 (23,35,'The A2 splits. The left two lanes go to Amsterdam, and the fork is painted on the map.'),
 (35,41,'Further out the camera zooms out with your speed, so you always see 10+ seconds ahead.'),
 (41,51,'A jam ahead near Vinkeveen: the warning, the delay in your arrival time, then the countdown.'),
 (51,61,'Turn on AR and the route lies on the camera image as a blue carpet, with boards at the turn.'),
 (61,73,'Coming into Amsterdam: the right lane for President Kennedylaan, and the turn painted on the road.'),
 (73,85,'Along the Singelgracht, the last turns to the Rijksmuseum.'),
 (85,88,'Drivr. Free and open, built on OpenStreetMap.')],
'nl':[(0,4,'Utrecht naar Amsterdam: 40 km over een echte Valhalla-route, getekend in Drivrs eigen kaartstijl.'),
 (4,13,'Weg bij de Jaarbeurs. Elk gebouw en elke straat komt uit OpenStreetMap.'),
 (13,23,'Zeven stroken, en de afslag is rechts. Drivr waarschuwt op tijd: nu naar rechts, tot 5 rijstroken.'),
 (23,35,'De A2 splitst. De linker twee stroken gaan naar Amsterdam, en de splitsing staat op de kaart.'),
 (35,41,'Verderop zoomt de camera uit met je snelheid, zodat je altijd 10+ seconden vooruit ziet.'),
 (41,51,'File bij Vinkeveen: de waarschuwing, de vertraging in je aankomsttijd en dan de aftelling.'),
 (51,61,'Zet AR aan en de route ligt als blauw tapijt op het camerabeeld, met borden bij de afslag.'),
 (61,73,'Amsterdam in: de rechter strook voor de President Kennedylaan, en de afslag op de weg getekend.'),
 (73,85,'Langs de Singelgracht, de laatste afslagen naar het Rijksmuseum.'),
 (85,88,'Drivr. Gratis en open, gebouwd op OpenStreetMap.')]}
ts=lambda s:f'00:{int(s)//60:02d}:{int(s)%60:02d}.000'
for l,c in cap.items():
    open(f'film/drivr-film.{l}.vtt','w').write('WEBVTT\n\n'+'\n'.join(f'{i+1}\n{ts(a)} --> {ts(b)}\n{t}\n' for i,(a,b,t) in enumerate(c)))
