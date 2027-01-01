"""Signed real app update-status hero check, independent of feed outcome."""
from collections import Counter
import re
import struct

TITLES = ("Check for updates", "Checking for updates", "You're up to date",
          "New update available", "Downloading update", "Ready to install",
          "Installation permission needed", "Update needs attention")

def hero_background(raw, bounds):
    width,height,fmt=struct.unpack_from("<III",raw)
    head=len(raw)-width*height*4
    assert 100<=width<=4096 and 100<=height<=4096 and fmt in (1,2,5) and head in (12,16)
    x1,y1,x2,y2=bounds
    assert 0<=x1<x2<=width and 0<=y1<y2<=height
    # The phase heading belongs to the card, not the CTA. Sample the actual
    # card row around its visible heading; color role is immutable #252525.
    pad=max(8,width//24)
    region=(width//18,max(0,y1-pad),width*17//18,min(height,y2+2*pad))
    colors=Counter()
    for y in range(region[1],region[3],2):
        for x in range(region[0],region[2],2):
            at=head+(y*width+x)*4
            rgb=tuple(raw[at:at+3])
            colors[rgb]+=1
    total=sum(colors.values())
    assert total
    return colors[(37,37,37)]/total, colors.most_common(5)

def assert_neutral_update_hero(raw, nodes):
    matches=[]
    for node in nodes:
        if node.get("text") not in TITLES:
            continue
        bounds=tuple(map(int,re.findall(r"\d+",node.get("bounds",""))))
        if len(bounds)==4 and bounds[0]<bounds[2] and bounds[1]<bounds[3]:
            matches.append(bounds)
    assert matches,"Actual update status title missing"
    # The heading appears above the ordinary action even if the text repeats.
    fraction,colors=hero_background(raw,min(matches,key=lambda b:b[1]))
    assert fraction>=.35,("Actual update status panel should use neutral raised surface",fraction,colors)
    print("UPDATER_HERO_NEUTRAL",round(fraction,3),colors,flush=True)

def self_test():
    w,h=300,500
    def fixture(rgb):return struct.pack("<IIII",w,h,1,0)+bytes((*rgb,255))*(w*h)
    bounds=(100,100,210,145)
    assert hero_background(fixture((37,37,37)),bounds)[0]==1
    assert hero_background(fixture((54,67,111)),bounds)[0]==0
