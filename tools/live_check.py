#!/usr/bin/env python3
"""Run app/src/main/assets/spool.js against the live m.facebook.com/reel/ page.

Uses desktop Chrome in phone emulation (same Blink engine as Android WebView), logged
out, with a stand-in for the native bridge. Re-run this when Facebook changes its page:

    pip install playwright && python3 tools/live_check.py [/path/to/chrome]
    python3 tools/live_check.py --ads-second-player    (ad checks on Facebook's other player)

Exit code 0 means every check passed.
"""
import asyncio, json, pathlib, re, sys
from playwright.async_api import async_playwright

ROOT = pathlib.Path(__file__).resolve().parent.parent
SCRIPT = (ROOT / "app/src/main/assets/spool.js").read_text()
# The agent the app sends (Links.browserUserAgent): Chrome's reduced form.
UA = ("Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) "
      "Chrome/159.0.0.0 Mobile Safari/537.36")
BRIDGE = "window.__msgs=[];window.spoolNative={postMessage:function(m){window.__msgs.push(JSON.parse(m))}};"
VIS = """()=>{const v=[...document.querySelectorAll('video')].find(v=>{const r=v.getBoundingClientRect(),m=innerHeight/2;return r.height>100&&r.top<m&&r.bottom>m});
  const p=[...document.querySelectorAll('div')].find(e=>{const s=getComputedStyle(e).scrollSnapType;return s&&s.startsWith('y')});
  return {found:!!v,muted:v?v.muted:null,paused:v?v.paused:null,t:v?+v.currentTime.toFixed(1):null,dur:v?+(v.duration||0).toFixed(1):null,top:p?Math.round(p.scrollTop):null,page:p?p.clientHeight:null,state:window.__spool?window.__spool.state():null}}"""
NEXT = "()=>{const p=[...document.querySelectorAll('div')].find(e=>{const s=getComputedStyle(e).scrollSnapType;return s&&s.startsWith('y')});p.scrollBy({top:p.clientHeight,behavior:'smooth'})}"
# Left edge and vertical centre of a visible "Tap to unmute" label, if the layout shows one.
PILL = """()=>{for(const e of document.querySelectorAll('span')){if(e.childElementCount||!/^Tap to unmute$/.test(e.textContent))continue;
  const r=e.getBoundingClientRect();if(r.top<0||r.bottom>innerHeight||!r.width)continue;
  const top=document.elementFromPoint(r.left+r.width/2,r.top+r.height/2);if(top&&(top===e||e.contains(top)||top.contains(e)))return [r.left,r.top+r.height/2]}return null}"""
# Text, images or buttons a person could still see on screen.
SEEN = """()=>{const out=[];for(const e of document.querySelectorAll('body *')){if(e.closest('[data-spool-hide]'))continue;
  const own=[...e.childNodes].filter(n=>n.nodeType===3).map(n=>n.textContent).join('').trim();
  if(!own&&!e.matches('[role=button],button,img,svg'))continue;const r=e.getBoundingClientRect();
  if(r.width<2||r.height<2||r.bottom<=0||r.top>=innerHeight||r.right<=0||r.left>=innerWidth)continue;
  if(!e.checkVisibility({checkOpacity:true,checkVisibilityCSS:true}))continue;
  out.push((own||e.tagName+(e.getAttribute('aria-label')?':'+e.getAttribute('aria-label'):'')).slice(0,30))}return out}"""
# Numbers the reels in the list, so a check can say which one is on screen. Returns the
# number of the one on screen now.
TAG = """()=>{const v=[...document.querySelectorAll('video')].find(v=>{const r=v.getBoundingClientRect(),m=innerHeight/2;return r.height>100&&r.top<m&&r.bottom>m});
  if(!v)return -1;let n=v;while(n.parentElement&&n.parentElement.offsetHeight<=innerHeight*1.5)n=n.parentElement;
  window.__list=n.parentElement;window.__n=window.__n||0;
  for(const s of window.__list.children)if(!s.hasAttribute('data-check-reel'))s.setAttribute('data-check-reel',window.__n++);
  return +n.getAttribute('data-check-reel')}"""
# Which reel is on screen, which are playing, and what has become of the ads.
WHERE = """()=>{const mid=innerHeight/2,all=[...document.querySelectorAll('[data-check-reel]')],num=e=>+e.getAttribute('data-check-reel');
  const on=all.filter(s=>{const r=s.getBoundingClientRect();return r.height>100&&r.top<mid&&r.bottom>mid}).map(num);
  const vids=[...document.querySelectorAll('video')].filter(v=>!v.paused);
  const p=[...document.querySelectorAll('div')].find(e=>{const s=getComputedStyle(e).scrollSnapType;return s&&s.startsWith('y')});
  const note=document.querySelector('[data-spool-note]');
  return {on:on.length===1?on[0]:on,playing:vids.map(v=>{const s=v.closest('[data-check-reel]');return s?num(s):-1}),
    loud:vids.filter(v=>!v.muted).map(v=>{const s=v.closest('[data-check-reel]');return s?num(s):-1}),
    top:p?Math.round(p.scrollTop):null,page:p?p.clientHeight:null,
    ads:[...document.querySelectorAll('[data-spool-ad]')].map(a=>num(a)+':'+a.getAttribute('data-spool-ad')+':'+getComputedStyle(a).display+':'+getComputedStyle(a).visibility),
    note:note?note.textContent:null}}"""
# Are these numbered reels all loaded and ordinary (one video each)? Signed-out Facebook
# mixes in a "Videos you may like" card holding several, which is never taken for an ad.
# The second player names each reel's player element and adds its <video> only when near;
# a small preview of another video beside the reel does not make it a card.
PLAIN = """(ks)=>ks.every(k=>{const s=document.querySelector('[data-check-reel="'+k+'"]');if(!s)return false;
  const players=[...s.querySelectorAll('[data-video-id]')],wide=e=>e.offsetWidth>=s.offsetWidth*0.6;
  if(players.length)return new Set(players.filter(wide).map(e=>e.getAttribute('data-video-id'))).size<=1;
  return [...s.querySelectorAll('video')].filter(wide).length===1})"""
# Puts an ad's label on a numbered reel, as on the signed-in viewer: a pill holding a
# megaphone glyph and the word "Ad". True if that reel exists and holds a video.
LABEL = """(k)=>{const s=document.querySelector('[data-check-reel="'+k+'"]');if(!s||!s.querySelector('video,[data-video-id]'))return false;
  const pill=document.createElement('div');pill.setAttribute('data-check-pill','');pill.innerHTML='<span>\\u{F3113}</span><span>Ad</span>';
  (s.querySelector('[role=button]')||s.firstElementChild||s).parentElement.appendChild(pill);return true}"""
# The signed-in site's prompts, rebuilt from a screenshot: plain elements, no button roles.
FAKE_PROMPTS = """()=>{window.__notNow=0;
  const open=document.createElement('div');open.id='fake-open';open.style.cssText='position:fixed;top:8px;right:8px;z-index:99999;background:#06f;color:#fff;padding:10px';
  open.innerHTML='<i>\\u{F3113}</i><span>Open app</span>';document.body.appendChild(open);
  const sheet=document.createElement('div');sheet.id='fake-sheet';sheet.style.cssText='position:fixed;left:0;right:0;bottom:0;height:300px;z-index:99999;background:#fff;color:#000';
  sheet.innerHTML='<h2>Facebook is better on the app</h2><p>Get the latest updates.</p><div id="fake-get"><span>Get app</span></div><div id="fake-no"><span>Not now</span></div>';
  sheet.querySelector('#fake-no').addEventListener('click',()=>{window.__notNow++;if(window.__close)sheet.remove()});
  document.body.appendChild(sheet)}"""
PROMPT_STATE = """()=>{const vis=id=>{const e=document.getElementById(id);return !e?'gone':getComputedStyle(e).visibility};
  return {open:vis('fake-open'),sheet:vis('fake-sheet'),pressed:window.__notNow}}"""
# What Facebook might do to its list far behind the viewer, reckoning one page per box.
# "spacer": the boxes go and one empty box as tall as that many pages takes their place.
# "shift": the boxes go and the pager is scrolled back by that many pages.
# "append": a box is added at the end.
# "rebuild": every box is replaced by a fresh copy, as a re-rendered list would be.
PRUNE = """(a)=>{const list=window.__list,pager=[...document.querySelectorAll('div')].find(e=>{const s=getComputedStyle(e).scrollSnapType;return s&&s.startsWith('y')});
  const h=pager.clientHeight,kids=a.reels.map(k=>list.querySelector(':scope > [data-check-reel="'+k+'"]')).filter(Boolean);
  if(a.how==='append'){const d=document.createElement('div');d.style.cssText='height:'+h+'px;flex:none';list.appendChild(d);return 1}
  if(a.how==='rebuild'){for(const k of [...list.children]){const c=k.cloneNode(true);c.removeAttribute('data-spool-ad');
    c.querySelectorAll('[data-spool-hide]').forEach(e=>e.removeAttribute('data-spool-hide'));list.replaceChild(c,k)}return list.children.length}
  if(kids.length!==a.reels.length)return 0;
  if(a.how==='spacer'){const d=document.createElement('div');d.style.cssText='height:'+kids.length*h+'px;flex:none';list.insertBefore(d,kids[0])}
  kids.forEach(k=>k.remove());
  if(a.how==='shift')pager.scrollTop=pager.scrollTop-kids.length*h;
  return kids.length}"""
NOTES = "()=>window.__msgs.filter(m=>m.t==='note').map(m=>m.text)"

results = []

async def swipe_down(cdp, pg):
    """A real finger drag down the screen: back to the previous reel."""
    async def touch(kind, y):
        points = [] if kind == "touchEnd" else [{"x": 200, "y": y, "id": 1}]
        await cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": points})
    await touch("touchStart", 200)
    for y in range(220, 720, 40):
        await touch("touchMove", y)
        await pg.wait_for_timeout(16)
    await touch("touchEnd", 0)
    await pg.wait_for_timeout(4000)

async def swipe(cdp, pg):
    """A real finger drag up the screen (trusted touch events)."""
    async def touch(kind, y):
        points = [] if kind == "touchEnd" else [{"x": 200, "y": y, "id": 1}]
        await cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": points})
    await touch("touchStart", 700)
    for y in range(680, 180, -40):
        await touch("touchMove", y)
        await pg.wait_for_timeout(16)
    await touch("touchEnd", 0)
    await pg.wait_for_timeout(4000)

def check(name, ok, detail=""):
    results.append(ok)
    print(("PASS " if ok else "FAIL ") + name + ("  " + str(detail) if detail else ""))

async def page(p, chrome, cfg):
    b = await p.chromium.launch(executable_path=chrome, headless=True,
                                args=["--no-sandbox", "--autoplay-policy=no-user-gesture-required"])
    ctx = await b.new_context(user_agent=UA, viewport={"width": 412, "height": 915}, is_mobile=True,
                              has_touch=True, locale="en-US")
    pg = await ctx.new_page()
    slot = '/*CONFIG*/{"sound":true,"advance":false,"casting":false,"clean":true,"skipAds":true,"seek":true}/*END*/'
    assert slot in SCRIPT, "spool.js config slot changed"
    src = SCRIPT.replace(slot, json.dumps(dict({"casting": False, "clean": False, "skipAds": True, "seek": True}, **cfg)))
    await pg.add_init_script(BRIDGE + src)
    await pg.goto("https://m.facebook.com/reel/", wait_until="domcontentloaded")
    await pg.wait_for_timeout(8000)
    return b, pg

async def dismiss_sheet(pg):
    if await pg.evaluate("()=>!!document.querySelector('[role=dialog][aria-modal=true]')"):
        await pg.touchscreen.tap(206, 300)
        await pg.wait_for_timeout(1200)

async def fresh(p, chrome, want_second_player, reels):
    """A page whose first few reels are ordinary ones, on the wanted player."""
    for attempt in range(80):
        b, pg = await page(p, chrome, {"sound": True, "advance": False, "clean": True})
        second = await pg.evaluate("()=>document.querySelectorAll('[data-video-id]').length") > 0
        await pg.wait_for_timeout(1500)
        first = await pg.evaluate(TAG)
        if (second or not want_second_player) and first >= 0 and \
                await pg.evaluate(PLAIN, [first + i for i in range(reels)]):
            return b, pg, first
        await b.close()
    return None, None, -1


async def ads(p, chrome, want_second_player=False):
    """Ads ahead of, behind and on the screen, and a list that will not close up."""
    b, pg, first = await fresh(p, chrome, want_second_player, 5)
    if not b:
        check("Facebook served a page with five ordinary reels within 80 tries", False); return
    cdp = await pg.context.new_cdp_session(pg)
    # ahead of the screen
    labelled = await pg.evaluate(LABEL, first + 1); await pg.wait_for_timeout(900)
    w = await pg.evaluate(WHERE)
    check("an ad ahead is taken out of the list without moving the view",
          labelled and w["ads"] == ["%d:gone:none:hidden" % (first + 1)] and w["on"] == first and w["top"] == 0, w)
    await swipe(cdp, pg); await pg.evaluate(TAG)
    w = await pg.evaluate(WHERE)
    check("one swipe goes straight to the reel after it, one page down, no blank reel between",
          w["on"] == first + 2 and w["top"] == w["page"], w)
    check("that reel is the only one playing, with sound", w["playing"] == [first + 2] and w["loud"] == [first + 2], w)
    await swipe_down(cdp, pg)
    w = await pg.evaluate(WHERE)
    check("swiping back returns to the reel before it, playing", w["on"] == first and w["playing"] == [first], w)
    # behind the screen: go two on, then label the reel just passed
    await swipe(cdp, pg); await swipe(cdp, pg); await pg.evaluate(TAG)
    w0 = await pg.evaluate(WHERE)
    labelled = await pg.evaluate(LABEL, first + 2); await pg.wait_for_timeout(900)
    w = await pg.evaluate(WHERE)
    check("an ad found behind is taken out and the reel on screen stays put and keeps playing",
          labelled and w0["on"] == first + 3 and w["on"] == first + 3 and w["playing"] == [first + 3]
          and "%d:gone:none:hidden" % (first + 2) in w["ads"], (w0, w))
    await swipe_down(cdp, pg)
    w = await pg.evaluate(WHERE)
    check("swiping back passes both removed ads in one go", w["on"] == first and w["playing"] == [first], w)
    # on the screen: the label turns up only once the ad is already the current reel
    await swipe(cdp, pg); await pg.evaluate(TAG)
    labelled = await pg.evaluate(LABEL, first + 3); await pg.wait_for_timeout(2500)
    w = await pg.evaluate(WHERE)
    check("an ad found while on screen gives way to the next reel, which plays with sound",
          labelled and w["on"] == first + 4 and w["playing"] == [first + 4] and w["loud"] == [first + 4], w)
    await swipe_down(cdp, pg)
    w = await pg.evaluate(WHERE)
    check("and from there swiping back still reaches the first reel", w["on"] == first and w["playing"] == [first], w)
    await pg.evaluate("()=>window.__spool.set({skipAds:false})"); await pg.wait_for_timeout(700)
    w = await pg.evaluate(WHERE)
    check("turning the setting off puts the ads back, again without moving the view",
          w["ads"] == [] and w["on"] == first, w)
    await b.close()
    # a list that does not close up when a reel is taken out
    b, pg, first = await fresh(p, chrome, want_second_player, 3)
    if not b:
        check("Facebook served a page with three ordinary reels within 80 tries", False); return
    cdp = await pg.context.new_cdp_session(pg)
    await pg.add_style_tag(content='html [data-spool-ad="gone"]{display:block!important}')
    labelled = await pg.evaluate(LABEL, first + 1); await pg.wait_for_timeout(900)
    w = await pg.evaluate(WHERE)
    check("where the list will not close up the ad is left in place, blanked",
          labelled and len(w["ads"]) == 1 and w["ads"][0].startswith("%d:kept:" % (first + 1))
          and w["ads"][0].endswith(":hidden") and w["note"] is None, w)
    await swipe(cdp, pg)
    w = await pg.evaluate(WHERE)
    check("arriving on it shows 'keep scrolling', stays silent and scrolls nowhere by itself",
          w["on"] == first + 1 and w["note"] == "Ad hidden \u00b7 keep scrolling" and w["loud"] == [] and w["top"] == w["page"], w)
    seen = await pg.evaluate(SEEN)
    check("that line is the only thing to see on it", seen == ["Ad hidden \u00b7 keep scrolling"], seen[:6])
    await swipe(cdp, pg); await pg.evaluate(TAG)
    w = await pg.evaluate(WHERE)
    check("the next swipe leaves it and the line goes away",
          w["on"] == first + 2 and w["note"] is None and w["loud"] == [first + 2], w)
    await b.close()

async def place(p, chrome, want_second_player=False):
    """The list changing behind the viewer must not move the reel on screen."""
    for how in ("spacer", "shift"):
        b, pg, first = await fresh(p, chrome, want_second_player, 5)
        if not b:
            check("Facebook served a page with five ordinary reels within 80 tries", False); return
        cdp = await pg.context.new_cdp_session(pg)
        await pg.evaluate(LABEL, first + 1); await pg.wait_for_timeout(900)
        for _ in range(3):
            await swipe(cdp, pg)
        await pg.evaluate(TAG)
        w0 = await pg.evaluate(WHERE)
        pruned = await pg.evaluate(PRUNE, {"how": how, "reels": [first, first + 1, first + 2]})
        await pg.wait_for_timeout(2500)
        w = await pg.evaluate(WHERE); notes = await pg.evaluate(NOTES)
        check("list pruned behind the viewer (%s): the reel on screen stays and keeps playing" % how,
              pruned == 3 and w0["on"] == first + 4 and w["on"] == first + 4 and w["playing"] == [first + 4], (w0, w))
        # With a spacer the browser itself keeps a snapped reel in place; with a shift it cannot.
        check("and the log says what happened (%s)" % how,
              any("(1 removed ads)" in n for n in notes) and (how != "shift" or any("put back" in n for n in notes)), notes)
        await swipe_down(cdp, pg)
        w = await pg.evaluate(WHERE)
        check("swiping back from there goes one reel back (%s)" % how, w["on"] == first + 3 and w["playing"] == [first + 3], w)
        if how == "spacer":
            await pg.evaluate(PRUNE, {"how": "append", "reels": []}); await pg.wait_for_timeout(1200)
            w = await pg.evaluate(WHERE); notes = await pg.evaluate(NOTES)
            check("a box added at the end moves nothing", w["on"] == first + 3 and notes[-1].endswith("nothing moved"), (w, notes[-2:]))
        await b.close()
    # A re-rendered list: every box new, the ad's box back in the list unmarked. Only the
    # second player names its reels, which is what lets the one on screen be found again.
    b, pg, first = await fresh(p, chrome, want_second_player, 5)
    if not b:
        check("Facebook served a page with five ordinary reels within 80 tries", False); return
    if await pg.evaluate("()=>document.querySelectorAll('[data-video-id]').length") == 0:
        print("SKIP rebuilt-list check (the common player does not name its reels)")
        await b.close(); return
    cdp = await pg.context.new_cdp_session(pg)
    await pg.evaluate(LABEL, first + 1); await pg.wait_for_timeout(900)
    for _ in range(3):
        await swipe(cdp, pg)
    await pg.evaluate(TAG)
    w0 = await pg.evaluate(WHERE)
    await pg.evaluate(PRUNE, {"how": "rebuild", "reels": []}); await pg.wait_for_timeout(1500)
    w = await pg.evaluate(WHERE); notes = await pg.evaluate(NOTES)
    check("list rebuilt from new boxes: the same reel is on screen and the ad is out again",
          w0["on"] == first + 4 and w["on"] == first + 4 and w["ads"] == ["%d:gone:none:hidden" % (first + 1)], (w0, w, notes[-2:]))
    await b.close()


async def saving(p, pg):
    """What the save button asks the page, and whether that address is a whole video."""
    cur = await pg.evaluate("()=>window.__spool.current()")
    second = await pg.evaluate("()=>document.querySelectorAll('[data-video-id]').length") > 0
    check("current() names the reel's video file on Facebook's CDN",
          cur["file"].startswith("https://") and ".fbcdn.net/" in cur["file"], cur["file"][:60])
    if second:
        check("and the reel's id (the second player names its reels)", cur["id"].isdigit(), cur["id"])
    if not cur["file"]:
        return
    # As the app fetches it: its own agent, no cookies, no referer.
    plain = await p.request.new_context(user_agent=UA)
    resp = await plain.get(cur["file"])
    body = await resp.body()
    check("that address answers a plain request with an MP4 holding picture and sound",
          resp.status == 200 and resp.headers.get("content-type", "").startswith("video/mp4")
          and body[4:8] == b"ftyp" and b"vide" in body and b"soun" in body,
          (resp.status, resp.headers.get("content-type"), len(body)))
    await plain.dispose()


async def seeking(pg):
    """The seek bar's two halves on the page: saying where playback is, and moving it."""
    ON = """()=>{const v=[...document.querySelectorAll('video')].find(v=>{const r=v.getBoundingClientRect(),m=innerHeight/2;return r.height>100&&r.top<m&&r.bottom>m});
      return v?{t:v.currentTime,dur:v.duration,paused:v.paused}:null}"""
    v = await pg.evaluate(ON)
    second = await pg.evaluate("()=>document.querySelectorAll('[data-video-id]').length") > 0
    if v and v["dur"] > 45 and not second:
        # Seen 29 December 2026: Facebook's own code sets the time back to 0 at once.
        print("SKIP seek checks (a %d-second reel on the common player, which Facebook resets to its start)" % v["dur"])
        return
    await pg.evaluate("()=>window.__spool.seek(0.1)"); await pg.wait_for_timeout(400)
    await pg.evaluate("()=>{window.__msgs.length=0}"); await pg.wait_for_timeout(2200)
    times = [m for m in await pg.evaluate("()=>window.__msgs") if m.get("t") == "time"]
    v = await pg.evaluate(ON)
    check("the page says where playback is, a few times a second",
          len(times) >= 4 and all(abs(m["dur"] - v["dur"]) < 0.1 and m["playing"] for m in times)
          and abs(times[-1]["pos"] - v["t"]) < 1.0, (len(times), times[-1:], v))
    ok = await pg.evaluate("()=>window.__spool.seek(0.5)"); await pg.wait_for_timeout(700)
    w = await pg.evaluate(ON)
    check("seek(0.5) moves the reel to its middle and it plays on from there",
          ok and 0 <= w["t"] - w["dur"] / 2 < 1.5 and not w["paused"], w)
    await pg.evaluate("()=>window.__spool.seek(0.05)"); await pg.wait_for_timeout(700)
    w = await pg.evaluate(ON)
    check("seek back towards the start works too", 0 <= w["t"] - w["dur"] * 0.05 < 1.5 and not w["paused"], w)
    await pg.evaluate("()=>window.__spool.seek(1)"); await pg.wait_for_timeout(150)
    w = await pg.evaluate(ON)
    check("seek(1) stops just short of the end", w["dur"] - 0.35 <= w["t"] <= w["dur"], w)
    await pg.evaluate("()=>window.__spool.seek(0.2)")


async def main():
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    chrome = args[0] if args else "/usr/bin/google-chrome"
    async with async_playwright() as p:
        if "--seek" in sys.argv:
            # Only the seek bar's page side, on whichever players Facebook serves in a few loads.
            seen = set()
            for attempt in range(40):
                if len(seen) == 2:
                    break
                b, pg = await page(p, chrome, {"sound": True, "advance": False, "clean": True})
                kind = "second" if await pg.evaluate("()=>document.querySelectorAll('[data-video-id]').length") else "common"
                if kind not in seen and await pg.evaluate("()=>document.querySelectorAll('video').length"):
                    seen.add(kind)
                    print("-- %s player" % kind)
                    await seeking(pg)
                    cur = await pg.evaluate("()=>window.__spool.current()")
                    if kind == "second":
                        check("the reel's id is there to build its link from", cur["id"].isdigit(), cur["id"])
                await b.close()
            print("\n%d/%d checks passed" % (sum(results), len(results)))
            sys.exit(0 if all(results) else 1)
        if "--save" in sys.argv:
            # Only the save lookup, on whichever players Facebook serves in a few loads.
            seen = set()
            for attempt in range(40):
                if len(seen) == 2:
                    break
                b, pg = await page(p, chrome, {"sound": True, "advance": False, "clean": True})
                kind = "second" if await pg.evaluate("()=>document.querySelectorAll('[data-video-id]').length") else "common"
                if kind not in seen and await pg.evaluate("()=>document.querySelectorAll('video').length"):
                    seen.add(kind)
                    print("-- %s player" % kind)
                    await saving(p, pg)
                await b.close()
            print("\n%d/%d checks passed" % (sum(results), len(results)))
            sys.exit(0 if all(results) else 1)
        if "--ads-second-player" in sys.argv:
            # Facebook serves one of two players at random; the signed-in site uses the
            # rarer one. This keeps reloading until it gets that one, then runs section 7.
            await ads(p, chrome, want_second_player=True)
            await place(p, chrome, want_second_player=True)
            print("\n%d/%d checks passed" % (sum(results), len(results)))
            sys.exit(0 if all(results) else 1)
        # 1. start with sound, across reels
        b, pg = await page(p, chrome, {"sound": True, "advance": False})
        s = await pg.evaluate(VIS)
        check("pager and a playing reel are found", s["found"] and s["top"] is not None and not s["paused"], s)
        check("first reel plays with sound", s["muted"] is False, s)
        await dismiss_sheet(pg)
        for n in (2, 3):
            await pg.evaluate(NEXT); await pg.wait_for_timeout(4500)
            s = await pg.evaluate(VIS)
            check(f"reel {n} plays with sound", s["found"] and s["muted"] is False and not s["paused"], s)
        # the page report the app's reel finder and diagnostics rely on
        msgs = await pg.evaluate("()=>window.__msgs")
        rep = next((m for m in msgs if m.get("t") == "page"), None)
        check("page report arrives and says a reel is showing",
              bool(rep) and rep.get("ok") is True and rep.get("videos", 0) >= 1 and rep.get("pager") is True,
              {k: rep.get(k) for k in ("ok", "ms", "videos", "pager", "text", "nodes")} if rep else None)
        d = await pg.evaluate("()=>window.__spool.describe()")
        on = [v for v in d["list"] if v["on"]]
        check("describe() sees the reel on screen with real dimensions",
              len(on) >= 1 and all(v["w"] > 0 and v["h"] > 0 and v["err"] == 0 for v in on), on)
        ids = await pg.evaluate("()=>window.__spool.ids()")
        check("reel ids can be read out of the page", len(ids) >= 1 and all(i.isdigit() for i in ids), ids)
        await saving(p, pg)
        await seeking(pg)
        # casting: the phone goes quiet and names the reel's video file
        await pg.evaluate("()=>{window.__msgs=[];window.__spool.set({casting:true})}"); await pg.wait_for_timeout(800)
        s = await pg.evaluate(VIS)
        reel = [m for m in await pg.evaluate("()=>window.__msgs") if m.get("t") == "reel"]
        check("casting mutes the phone", s["muted"] is True, s)
        check("casting reports the reel's video file", len(reel) == 1 and reel[0]["src"].startswith("https://")
              and ".fbcdn.net/" in reel[0]["src"], [r["src"][:60] for r in reel])
        await pg.evaluate("()=>{window.__msgs=[]}")
        await pg.evaluate(NEXT); await pg.wait_for_timeout(4500)
        s = await pg.evaluate(VIS)
        reel2 = [m for m in await pg.evaluate("()=>window.__msgs") if m.get("t") == "reel"]
        check("the next reel is reported too, and stays muted on the phone",
              len(reel2) >= 1 and reel2[-1]["src"] != reel[0]["src"] and s["muted"] is True,
              ([r["src"][:50] for r in reel2], s["muted"]))
        await pg.evaluate("()=>window.__spool.set({casting:false})"); await pg.wait_for_timeout(800)
        s = await pg.evaluate(VIS)
        check("sound returns to the phone when casting stops", s["muted"] is False, s)
        # leaving and returning to the app pauses and resumes the reel
        await pg.evaluate("()=>window.__spool.background()"); await pg.wait_for_timeout(700)
        s = await pg.evaluate(VIS)
        check("reel pauses when the app goes to the background", s["paused"] is True, s)
        await pg.evaluate("()=>window.__spool.foreground()"); await pg.wait_for_timeout(1500)
        s = await pg.evaluate(VIS)
        check("reel resumes with sound when the app returns", s["paused"] is False and s["muted"] is False, s)
        # 2. the person's own mute tap wins. Facebook serves more than one layout; only
        #    some show a mute control once sound is on, so this part can be skipped.
        pill = await pg.evaluate(PILL)
        if pill:
            await pg.touchscreen.tap(pill[0] + 20, pill[1]); await pg.wait_for_timeout(1200)  # "Tap to unmute"
            await pg.touchscreen.tap(pill[0] - 12, pill[1]); await pg.wait_for_timeout(1500)  # speaker toggle
            s = await pg.evaluate(VIS)
            check("tapping the site's mute control mutes and is remembered",
                  s["muted"] is True and s["state"]["userMuted"] is True, s)
            await pg.evaluate(NEXT); await pg.wait_for_timeout(4500)
            s = await pg.evaluate(VIS)
            check("next reel stays muted after the person muted", s["muted"] is True, s)
            await pg.touchscreen.tap(pill[0] - 12, pill[1]); await pg.wait_for_timeout(1500)
            s = await pg.evaluate(VIS)
            check("tapping again restores sound", s["muted"] is False and s["state"]["userMuted"] is False, s)
        else:
            print("SKIP mute-control checks (this layout hides the control once sound is on)")
        # 3. share sheet -> Copy link reaches the bridge
        try:
            await pg.get_by_role("button", name=re.compile("^Share")).first.tap(timeout=5000)
            await pg.wait_for_timeout(2500)
            await pg.get_by_text("Copy link", exact=True).first.tap(timeout=4000)
            await pg.wait_for_timeout(1500)
        except Exception as e:
            print("   (share flow error: %s)" % str(e)[:160])
        msgs = await pg.evaluate("()=>window.__msgs")
        check("Copy link sends the reel URL to the bridge",
              any(m.get("t") == "copy" and "/reel/" in m.get("text", "") for m in msgs), msgs)
        await b.close()

        # 4. auto-advance
        b, pg = await page(p, chrome, {"sound": True, "advance": True})
        s0 = await pg.evaluate(VIS)
        if s0["state"]["sheet"]:
            await pg.wait_for_timeout(int((s0["dur"] or 20) * 1000) + 3000)
            s1 = await pg.evaluate(VIS)
            # Only meaningful if Facebook kept its sheet up for the whole reel.
            if s1["state"]["sheet"]:
                check("does not advance while a sheet is open", s1["top"] == s0["top"], (s0, s1))
            else:
                print("SKIP sheet check (Facebook closed its own sheet during the reel)")
        else:
            print("SKIP sheet check (this layout shows no log-in sheet)")
        await dismiss_sheet(pg)
        s0 = await pg.evaluate(VIS)
        left = max(0.0, (s0["dur"] or 20) - (s0["t"] or 0))
        await pg.wait_for_timeout(int(left * 1000) + 5000)
        s1 = await pg.evaluate(VIS)
        check("advances to the next reel when one ends", s1["top"] >= s0["top"] + s0["page"] - 2, (s0, s1))
        check("the next reel is playing with sound", s1["found"] and not s1["paused"] and s1["muted"] is False, s1)
        # live settings change
        await pg.evaluate("()=>window.__spool.set({advance:false})")
        left = max(0.0, (s1["dur"] or 20) - (s1["t"] or 0))
        await pg.wait_for_timeout(int(left * 1000) + 4000)
        s2 = await pg.evaluate(VIS)
        check("turning auto-advance off takes effect without a reload", s2["top"] == s1["top"], (s1, s2))
        await b.close()

        # 5. sound off leaves the site's own muted start alone
        b, pg = await page(p, chrome, {"sound": False, "advance": False})
        s = await pg.evaluate(VIS)
        check("with 'start with sound' off the reel stays muted", s["found"] and s["muted"] is True, s)
        await pg.evaluate("()=>window.__spool.set({sound:true})"); await pg.wait_for_timeout(800)
        s = await pg.evaluate(VIS)
        check("turning sound on takes effect without a reload", s["muted"] is False, s)
        await b.close()
        # 6. clear view: nothing but the video, and the page still works underneath
        b, pg = await page(p, chrome, {"sound": True, "advance": False, "clean": True})
        await pg.wait_for_timeout(1500)
        s = await pg.evaluate(VIS)
        seen = await pg.evaluate(SEEN)
        check("clear view leaves no text or buttons on the reel", s["found"] and len(seen) <= 1, seen[:6])
        check("Facebook's prompt is closed, not just hidden", s["state"]["sheet"] is False
              and not await pg.evaluate("()=>/#$/.test(location.href)"), await pg.evaluate("()=>location.href"))
        check("the reel plays with sound in clear view", not s["paused"] and s["muted"] is False, s)
        await swipe(await pg.context.new_cdp_session(pg), pg)
        s2 = await pg.evaluate(VIS)
        seen = await pg.evaluate(SEEN)
        check("a finger swipe still moves to the next reel", s2["top"] >= s["top"] + s["page"] - 2, (s["top"], s2["top"]))
        check("the next reel is cleared too", len(seen) <= 1, seen[:6])
        await pg.evaluate("()=>window.__spool.set({clean:false})"); await pg.wait_for_timeout(700)
        check("turning clear view off brings Facebook's controls back",
              len(await pg.evaluate(SEEN)) > 5, len(await pg.evaluate(SEEN)))
        check("the 'Open app' button stays hidden either way",
              not any("Open app" in x for x in await pg.evaluate(SEEN)), None)
        await b.close()
        # 7. sponsored reels. Signed out there are no ads, so ordinary reels are given
        #    the label a real ad carries.
        await ads(p, chrome)

        # 7b. Facebook changing its list behind the viewer.
        await place(p, chrome)
        # 8. the signed-in site's own prompts (plain elements, no button roles)
        b, pg = await page(p, chrome, {"sound": True, "advance": False, "clean": False})
        await pg.wait_for_timeout(1000)
        await pg.evaluate("()=>{window.__close=true}")
        await pg.evaluate(FAKE_PROMPTS); await pg.wait_for_timeout(1500)
        st = await pg.evaluate(PROMPT_STATE)
        check("an unmarked 'Open app' control is hidden", st["open"] == "hidden", st)
        check("the 'better on the app' sheet is closed by pressing its Not now",
              st["pressed"] == 1 and st["sheet"] == "gone", st)
        await pg.evaluate("()=>{window.__close=false}")
        await pg.evaluate("()=>{document.getElementById('fake-open').remove()}")
        await pg.evaluate(FAKE_PROMPTS); await pg.wait_for_timeout(2200)
        st = await pg.evaluate(PROMPT_STATE)
        check("a sheet that ignores the press is hidden instead", st["pressed"] >= 1 and st["sheet"] == "hidden", st)
        s = await pg.evaluate(VIS)
        seen = await pg.evaluate(SEEN)
        check("the reel and Facebook's own controls are untouched by this",
              s["found"] and not s["paused"] and len(seen) > 5, len(seen))
        await b.close()
    print("\n%d/%d checks passed" % (sum(results), len(results)))
    sys.exit(0 if all(results) else 1)

asyncio.run(main())
