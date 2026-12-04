"""
Draws the 4x2 widget's weather backgrounds (one per Sky value) as SVG, then renders them to
WebP in app/src/main/res/drawable-nodpi/ with Playwright's Chromium.

    python3 tools/widget_skies/scenes.py            # writes the SVGs to tools/widget_skies/out/
    node tools/widget_skies/render.js               # renders out/*.svg to PNG
    python3 tools/widget_skies/scenes.py --webp     # converts the PNGs to WebP in res/

Scenes are 470x252 (the widget's 4x2 shape); the widget crops them to fit its size.
"""
import os, sys
import random, math
W,H=470,252
def R(seed): return random.Random(seed)
DEFS="""<defs>
<filter id='b2' x='-50%' y='-50%' width='200%' height='200%'><feGaussianBlur stdDeviation='2'/></filter>
<filter id='b6' x='-50%' y='-50%' width='200%' height='200%'><feGaussianBlur stdDeviation='6'/></filter>
<filter id='b12' x='-50%' y='-50%' width='200%' height='200%'><feGaussianBlur stdDeviation='12'/></filter>
<filter id='b24' x='-50%' y='-50%' width='200%' height='200%'><feGaussianBlur stdDeviation='24'/></filter>
</defs>"""
def sky(stops,id):
    s="".join(f"<stop offset='{o}' stop-color='{c}'/>" for o,c in stops)
    return f"<linearGradient id='{id}' x1='0' y1='0' x2='0.35' y2='1'>{s}</linearGradient><rect width='{W}' height='{H}' fill='url(#{id})'/>"
def cloud(x,y,s,top,bot,op,id,blur='b2'):
    # puffy cloud: union of circles with vertical gradient
    g=f"<linearGradient id='{id}' x1='0' y1='0' x2='0' y2='1'><stop offset='0' stop-color='{top}'/><stop offset='1' stop-color='{bot}'/></linearGradient>"
    circ=[(0,0,28),(30,-14,34),(66,-4,30),(92,8,22),(-24,10,20),(40,12,30)]
    c="".join(f"<circle cx='{x+dx*s}' cy='{y+dy*s}' r='{r*s}'/>" for dx,dy,r in circ)
    base=f"<rect x='{x-24*s}' y='{y+6*s}' width='{118*s}' height='{26*s}' rx='{13*s}'/>"
    return g+f"<g fill='url(#{id})' opacity='{op}' filter='url(#{blur})'>{c}{base}</g>"
def sun(cx,cy,r,core='#FFF6C8',halo='#FFE48A',hop=.55,rays=True):
    s=f"<radialGradient id='h{cx}{cy}'><stop offset='0' stop-color='{halo}' stop-opacity='{hop}'/><stop offset='1' stop-color='{halo}' stop-opacity='0'/></radialGradient>"
    s+=f"<circle cx='{cx}' cy='{cy}' r='{r*4.2}' fill='url(#h{cx}{cy})'/>"
    if rays:
        for i in range(12):
            a=i*30+8
            x1=cx+math.cos(math.radians(a-3))*r*6; y1=cy+math.sin(math.radians(a-3))*r*6
            x2=cx+math.cos(math.radians(a+3))*r*6; y2=cy+math.sin(math.radians(a+3))*r*6
            s+=f"<polygon points='{cx},{cy} {x1},{y1} {x2},{y2}' fill='#FFF3C0' opacity='0.07'/>"
    s+=f"<circle cx='{cx}' cy='{cy}' r='{r}' fill='{core}' opacity='.6' filter='url(#b6)'/>"
    return s
def stars(seed,n,maxy):
    r=R(seed); s=""
    for i in range(n):
        x=r.uniform(0,W); y=r.uniform(0,maxy); rr=r.choice([.6,.8,1,1,1.3,1.7]); o=r.uniform(.35,.95)
        s+=f"<circle cx='{x:.1f}' cy='{y:.1f}' r='{rr}' fill='#fff' opacity='{o:.2f}'/>"
        if rr>1.5: s+=f"<circle cx='{x:.1f}' cy='{y:.1f}' r='5' fill='#cfe0ff' opacity='.18' filter='url(#b2)'/>"
    return s
def moon(cx,cy,r,op=1):
    return (f"<radialGradient id='mg'><stop offset='0' stop-color='#E8EEFF' stop-opacity='.35'/><stop offset='1' stop-color='#E8EEFF' stop-opacity='0'/></radialGradient>"
     f"<circle cx='{cx}' cy='{cy}' r='{r*4}' fill='url(#mg)' opacity='{op}'/>"
     f"<mask id='mm'><rect width='{W}' height='{H}' fill='#fff'/><circle cx='{cx+r*.45}' cy='{cy-r*.3}' r='{r*.92}' fill='#000'/></mask>"
     f"<circle cx='{cx}' cy='{cy}' r='{r}' fill='#FFF8E1' mask='url(#mm)' opacity='{.92*op}'/>")
def rain(seed,n,op,angle=14,col='#DCE8FF'):
    r=R(seed); s=""
    for i in range(n):
        x=r.uniform(-30,W+10); y=r.uniform(-20,H); L=r.uniform(10,26)
        dx=math.tan(math.radians(angle))*L
        s+=f"<line x1='{x:.1f}' y1='{y:.1f}' x2='{x-dx:.1f}' y2='{y+L:.1f}' stroke='{col}' stroke-width='{r.choice([1,1,1.3])}' stroke-linecap='round' opacity='{r.uniform(op*.4,op):.2f}'/>"
    return s
def snow(seed,n):
    r=R(seed); s=""
    for i in range(n):
        x=r.uniform(0,W); y=r.uniform(0,H); rr=r.choice([1.2,1.6,2,2.5,3.2]); 
        s+=f"<circle cx='{x:.1f}' cy='{y:.1f}' r='{rr}' fill='#fff' opacity='{r.uniform(.35,.8):.2f}' {'filter=\"url(#b2)\"' if rr>2.4 else ''}/>"
    return s
def hills(col,op,y0,amp,seed):
    r=R(seed); pts=[(0,H)]; 
    for i in range(0,W+40,40): pts.append((i,y0+amp*math.sin(i/70+seed)+r.uniform(-4,4)))
    pts.append((W,H))
    return f"<polygon points='{' '.join(f'{x:.0f},{y:.0f}' for x,y in pts)}' fill='{col}' opacity='{op}'/>"
def fogbands(seed,ys,op):
    return "".join(f"<rect x='-60' y='{y}' width='{W+120}' height='22' rx='11' fill='#E8EDF2' opacity='{op}' filter='url(#b12)'/>" for y in ys)
def trees(seed,col,op,base):
    r=R(seed); s=""
    for i in range(14):
        x=r.uniform(0,W); h=r.uniform(26,60); w=h*.35
        s+=f"<polygon points='{x:.0f},{base-h:.0f} {x-w:.0f},{base} {x+w:.0f},{base}' fill='{col}' opacity='{op}'/>"
    return s
def scrim():  # keeps the text area at top-left readable
    return (f"<radialGradient id='sc' cx='0.2' cy='0.15' r='0.7'><stop offset='0' stop-color='#000' stop-opacity='.14'/><stop offset='1' stop-color='#000' stop-opacity='0'/></radialGradient>"
            f"<rect width='{W}' height='{H}' fill='url(#sc)'/>"
            f"<radialGradient id='sc2' cx='0.85' cy='0.12' r='0.4'><stop offset='0' stop-color='#000' stop-opacity='.16'/><stop offset='1' stop-color='#000' stop-opacity='0'/></radialGradient><rect width='{W}' height='{H}' fill='url(#sc2)'/>")
def bolt(x,y,s):
    p=f"M{x+14*s} {y} L{x} {y+46*s} H{x+12*s} L{x+4*s} {y+86*s} L{x+30*s} {y+34*s} H{x+17*s} L{x+26*s} {y}Z"
    return f"<path d='{p}' fill='#FFE89A' opacity='.35' filter='url(#b6)'/><path d='{p}' fill='#FFF4C8' opacity='.4'/>"

SCENES={
"clear":lambda: sky([(0,'#2F6FC4'),(.6,'#4E8ED6'),(1,'#86B8E8')],'s')+sun(462,-6,24,hop=.5)+f"<rect y='{H-60}' width='{W}' height='60' fill='#fff' opacity='.08' filter='url(#b12)'/>"+cloud(40,215,.5,'#fff','#dfe9f5',.25,'c1','b6'),
"hot":lambda: sky([(0,'#B9471E'),(.55,'#D9692A'),(1,'#EFA24A')],'s')+sun(462,-6,30,'#FFF2C0','#FFD27A',.7)+"".join(f"<path d='M-10 {y} q 30 -5 60 0 t 60 0 t 60 0 t 60 0 t 60 0 t 60 0 t 60 0 t 60 0 t 60 0' fill='none' stroke='#FFE0A0' stroke-width='2' opacity='.13' filter='url(#b2)'/>" for y in (205,222,239)),
"partly":lambda: sky([(0,'#3C6DAE'),(.6,'#5C8BC4'),(1,'#93B4D6')],'s')+sun(455,-4,20,hop=.4)+cloud(330,70,1.0,'#FFFFFF','#C9D6E6',.55,'c1')+cloud(40,205,.9,'#FFFFFF','#C9D6E6',.3,'c2','b6')+cloud(210,150,.6,'#FFFFFF','#C9D6E6',.22,'c3','b6'),
"overcast":lambda: sky([(0,'#46515F'),(.6,'#5D6979'),(1,'#7C8796')],'s')+cloud(-30,30,1.4,'#9AA5B3','#6B7686',.55,'c1','b6')+cloud(190,10,1.6,'#A6B0BC','#717C8C',.5,'c2','b6')+cloud(340,60,1.2,'#9AA5B3','#6B7686',.45,'c3','b6')+cloud(60,190,1.5,'#8F9AA8','#5F6A79',.45,'c4','b12')+cloud(300,205,1.3,'#8F9AA8','#5F6A79',.4,'c5','b12'),
"golden":lambda: sky([(0,'#3B2F6B'),(.45,'#8A4F86'),(.8,'#D9785F'),(1,'#F2A867')],'s')+sun(110,H-30,26,'#FFE2A8','#FFB870',.75,False)+hills('#3A2546',.75,H-38,10,1)+hills('#24172F',.85,H-20,7,3)+stars(5,10,60),
"night":lambda: sky([(0,'#0A1128'),(.6,'#16224A'),(1,'#2A3A68')],'s')+f"<rect x='-40' y='40' width='{W+80}' height='40' fill='#9fb4ff' opacity='.06' transform='rotate(-14 235 126)' filter='url(#b24)'/>"+stars(1,90,H)+moon(330,20,13),
"nightcloud":lambda: sky([(0,'#141A26'),(.6,'#1F2838'),(1,'#33405A')],'s')+moon(330,18,12,.5)+cloud(330,48,1.1,'#5A6680','#2A3346',.6,'c1','b6')+cloud(-20,60,1.3,'#4A5570','#262E40',.5,'c2','b6')+cloud(160,200,1.5,'#4A5570','#262E40',.45,'c3','b12')+stars(2,14,40),
"rain":lambda: sky([(0,'#2C3B50'),(.6,'#3F536D'),(1,'#5B7290')],'s')+cloud(-30,10,1.5,'#6C7B90','#3C4A5E',.6,'c1','b6')+cloud(230,0,1.7,'#72819A','#3C4A5E',.55,'c2','b6')+rain(3,130,.38),
"rainnight":lambda: sky([(0,'#0F1622'),(.6,'#1B2638'),(1,'#2B3A52')],'s')+cloud(-30,10,1.5,'#3A475C','#1B2433',.6,'c1','b6')+cloud(230,0,1.7,'#3E4C62','#1B2433',.55,'c2','b6')+rain(4,120,.3,14,'#AFC4E8')+f"<rect y='{H-30}' width='{W}' height='30' fill='#7FA0D0' opacity='.07' filter='url(#b12)'/>",
"fog":lambda: sky([(0,'#4A5560'),(.6,'#5C6772'),(1,'#727D88')],'s')+trees(7,'#2E3740',.22,H-6)+fogbands(1,[150,185,215],.32)+trees(9,'#3A444E',.16,H-40)+fogbands(2,[35,80,120],.22),
"snow":lambda: sky([(0,'#3F5A7C'),(.6,'#55718F'),(1,'#7A93AE')],'s')+cloud(-20,15,1.4,'#B8C6D6','#7F92A8',.4,'c1','b6')+cloud(250,5,1.6,'#B8C6D6','#7F92A8',.38,'c2','b6')+f"<ellipse cx='{W*.3}' cy='{H+30}' rx='260' ry='55' fill='#EAF1F8' opacity='.25' filter='url(#b6)'/><ellipse cx='{W*.85}' cy='{H+40}' rx='200' ry='55' fill='#EAF1F8' opacity='.2' filter='url(#b6)'/>"+snow(6,70),
"storm":lambda: sky([(0,'#1C1830'),(.6,'#2E2850'),(1,'#463C6C')],'s')+f"<circle cx='370' cy='70' r='90' fill='#C8B8FF' opacity='.12' filter='url(#b24)'/>"+cloud(-30,10,1.5,'#4E4670','#221E36',.65,'c1','b6')+cloud(230,0,1.7,'#544B78','#221E36',.6,'c2','b6')+bolt(300,60,1.1)+rain(8,90,.28,16,'#C9C3F0'),
}
def bg_svg(k):
    import re
    body=DEFS+SCENES[k]()+scrim()
    body=re.sub(r"id='(\w+)'",lambda m:f"id='{k}_{m.group(1)}'",body)
    body=re.sub(r"url\(#(\w+)\)",lambda m:f"url(#{k}_{m.group(1)})",body)
    return f"<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 {W} {H}' width='{W}' height='{H}' preserveAspectRatio='xMidYMid slice'>{body}</svg>"


NAMES={'clear': 'clear_day', 'hot': 'hot_day', 'partly': 'partly_day', 'overcast': 'overcast_day', 'golden': 'golden', 'night': 'clear_night', 'nightcloud': 'cloudy_night', 'rain': 'rain', 'rainnight': 'rain_night', 'fog': 'fog', 'snow': 'snow', 'storm': 'storm'}

if __name__ == "__main__":
    here=os.path.dirname(os.path.abspath(__file__)); out=os.path.join(here,"out"); os.makedirs(out,exist_ok=True)
    if "--webp" in sys.argv:
        from PIL import Image
        res=os.path.join(here,"..","..","app","src","main","res","drawable-nodpi")
        os.makedirs(res,exist_ok=True)
        for k,n in NAMES.items():
            Image.open(os.path.join(out,n+".png")).convert("RGB").save(os.path.join(res,"widget_sky_"+n+".webp"),"WEBP",quality=82,method=6)
    else:
        for k,n in NAMES.items():
            open(os.path.join(out,n+".svg"),"w").write(bg_svg(k))
