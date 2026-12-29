/*
 * Spool page helper. Injected into facebook.com pages at document start.
 *
 * It depends only on standard web APIs (HTMLMediaElement events, CSS scroll snap,
 * ARIA dialog markup), never on Facebook's generated class names or on text in any
 * language, so layout experiments on Facebook's side are unlikely to break it.
 *
 * Behaviour observed on m.facebook.com/reel/ (December 2026) that this relies on:
 *   - every reel is a <video> inside one vertical "scroll-snap-type: y mandatory" pager
 *   - videos start muted; the site keeps whatever muted state the element is given
 *   - "ended" fires at the end of a reel, after which the site restarts the same reel
 *   - "Copy link" in the site's share sheet calls navigator.clipboard.writeText(url)
 *   - Facebook serves two players. In one a reel's <video> plays straight from an https
 *     file on *.fbcdn.net. In the other the <video> has a blob: address, and it sits in a
 *     [data-mcomponent="MVideo"] element carrying data-video-id and data-video-url, the
 *     same kind of https file. Either way that file is what casting sends to the TV.
 *   - the site answers a "pause" event on the active reel by calling play() again
 */
(function () {
  'use strict';
  if (window.top !== window || window.__spool) return;

  var cfg = /*CONFIG*/{"sound":true,"advance":false,"casting":false,"clean":true,"skipAds":true,"seek":true}/*END*/;

  function send(msg) {
    try { window.spoolNative.postMessage(JSON.stringify(msg)); } catch (e) { /* no bridge */ }
  }
  // A line for the app's Diagnostics log: numbers and fixed words only, never page text.
  var told = 0;
  function tell(text) { if (told++ < 80) send({ t: 'note', text: text }); }

  // When Spool itself last moved the pager, so its moves and Facebook's can be told
  // apart in the log (see "keeping the place").
  var movedAt = 0;
  function moveTo(pager, top) {
    movedAt = Date.now();
    pager.scrollTop = top;
  }

  // ---- clipboard and share: hand them to Android --------------------------------
  // The WebView has no share sheet of its own and may refuse clipboard writes.
  function copy(text) { send({ t: 'copy', text: String(text) }); return Promise.resolve(); }
  try {
    if (navigator.clipboard) navigator.clipboard.writeText = copy;
    else Object.defineProperty(navigator, 'clipboard', { value: { writeText: copy }, configurable: true });
  } catch (e) { /* leave the page's own clipboard path alone */ }
  if (!navigator.share) {
    try {
      navigator.share = function (d) {
        d = d || {};
        send({ t: 'share', title: String(d.title || ''), text: String(d.text || ''), url: String(d.url || '') });
        return Promise.resolve();
      };
      navigator.canShare = function (d) { return !(d && d.files && d.files.length); };
    } catch (e) { /* ignore */ }
  }

  // ---- helpers ------------------------------------------------------------------
  function isVideo(el) { return el instanceof HTMLVideoElement; }

  // The reel on screen is the video covering the middle of the viewport.
  function onScreen(v) {
    var r = v.getBoundingClientRect(), mid = window.innerHeight / 2;
    return r.height > 100 && r.top < mid && r.bottom > mid;
  }
  function currentVideo() {
    var all = document.querySelectorAll('video');
    for (var i = 0; i < all.length; i++) if (onScreen(all[i])) return all[i];
    return null;
  }
  function pagerOf(el) {
    for (var n = el.parentElement; n; n = n.parentElement) {
      var snap = getComputedStyle(n).scrollSnapType;
      if (snap && snap.indexOf('y') === 0 && n.scrollHeight > n.clientHeight + 1) return n;
    }
    return null;
  }
  var HIDE = 'data-spool-hide', AD = 'data-spool-ad', MEDIA = 'video, [data-video-id]';
  // A sheet (comments, share, a log-in prompt) is open over the reel. One this script
  // has hidden does not count.
  function sheetOpen() {
    var open = document.querySelectorAll('[role="dialog"][aria-modal="true"]');
    for (var i = 0; i < open.length; i++) if (!open[i].closest('[' + HIDE + ']')) return true;
    return false;
  }
  function typing() {
    var a = document.activeElement;
    return !!a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA' || a.isContentEditable);
  }

  // ---- start with sound ---------------------------------------------------------
  // The person's own mute choice always wins: if they tap and the reel that was
  // playing changes its muted state, remember that and stop overriding it.
  var userMuted = false, tapAt = 0, tapVideo = null, tapMuted = false, touchAt = 0;

  document.addEventListener('click', function (e) {
    if (!e.isTrusted) return;
    tapAt = Date.now();
    tapVideo = currentVideo();
    tapMuted = tapVideo ? tapVideo.muted : false;
  }, true);
  ['touchstart', 'touchmove', 'pointerdown', 'wheel'].forEach(function (name) {
    document.addEventListener(name, function (e) { if (e.isTrusted) touchAt = Date.now(); }, { capture: true, passive: true });
  });

  document.addEventListener('volumechange', function (e) {
    var v = e.target;
    if (cfg.casting) return; // the app, not the person, is muting the phone
    if (isVideo(v) && v === tapVideo && Date.now() - tapAt < 1200 && v.muted !== tapMuted) {
      userMuted = v.muted;
      tapMuted = v.muted;
    }
  }, true);

  function giveSound(v) {
    if (!isVideo(v)) return;
    if (v.closest('[' + AD + ']')) { if (!v.muted) v.muted = true; return; } // a blanked ad stays silent
    if (!onScreen(v)) return;
    if (cfg.casting) {
      // The TV has the sound; the phone carries on silently as the remote.
      if (!v.muted) v.muted = true;
    } else if (cfg.sound && !userMuted && v.muted && !v.paused) {
      v.muted = false;
    }
  }

  // ---- casting: tell the app which video file the reel on screen plays ------------
  function isFile(url) { return /^https:\/\/[^\/]+\.fbcdn\.net\//.test(url || ''); }
  // The plain video file behind a reel: the element's own address, or the one its
  // player element carries when the page assembles the video itself (blob:).
  function fileOf(v) {
    var src = v.currentSrc || v.src || '';
    if (isFile(src)) return src;
    for (var n = v.parentElement, depth = 0; n && depth < 10; n = n.parentElement, depth++) {
      var url = n.getAttribute('data-video-url');
      if (isFile(url)) return url;
    }
    return src;
  }
  var announced = '';
  function announce(v) {
    if (!cfg.casting || !isVideo(v) || !onScreen(v) || v.closest('[' + AD + ']')) return;
    var src = fileOf(v);
    if (src === announced) return;
    announced = src;
    send({
      t: 'reel', src: src, title: document.title.slice(0, 120),
      dur: isFinite(v.duration) ? v.duration : 0, pos: v.currentTime || 0
    });
  }

  ['play', 'playing'].forEach(function (name) {
    document.addEventListener(name, function (e) { giveSound(e.target); announce(e.target); }, true);
  });

  // ---- seek bar -----------------------------------------------------------------
  // The app draws a line along the bottom of the screen and lets a sideways drag there
  // scrub through the reel. For that it is told where playback is: on every change, and
  // otherwise as often as the video reports its time (about four times a second).
  // Checked live, 29 December 2026: on the second player (the signed-in one) setting
  // `currentTime` sticks for every reel tried, 13 to 81 seconds long, and near the end
  // the reel simply starts over. On the common player it sticks for short reels, but
  // for long ones (81 s and 168 s were seen) Facebook's own code sets the time straight
  // back to 0, so those cannot be scrubbed from here.
  var timeSent = 0;
  function sendTime(v, now) {
    if (!cfg.seek) return;
    var stamp = Date.now();
    if (!now && stamp - timeSent < 200) return;
    timeSent = stamp;
    var ok = isVideo(v) && onScreen(v) && !v.closest('[' + AD + ']') && isFinite(v.duration) && v.duration > 0.5;
    send(ok ? {
      t: 'time', pos: v.currentTime || 0, dur: v.duration,
      playing: !v.paused && !v.ended && v.readyState >= 3, rate: v.playbackRate || 1
    } : { t: 'time', dur: 0 });
  }
  document.addEventListener('timeupdate', function (e) {
    if (isVideo(e.target) && e.target === currentVideo()) sendTime(e.target, false);
  }, true);
  ['play', 'playing', 'pause', 'waiting', 'seeked', 'durationchange', 'ratechange', 'ended'].forEach(function (name) {
    document.addEventListener(name, function (e) {
      if (isVideo(e.target) && e.target === currentVideo()) sendTime(e.target, true);
    }, true);
  });
  function seek(fraction) {
    var v = currentVideo();
    if (!v || v.closest('[' + AD + ']') || !isFinite(v.duration) || v.duration <= 0.5) return false;
    var f = Math.max(0, Math.min(1, +fraction || 0));
    // Stop short of the very end, which would count as the reel finishing.
    v.currentTime = Math.min(f * v.duration, Math.max(0, v.duration - 0.3));
    return true;
  }

  // ---- auto-advance -------------------------------------------------------------
  function advance(v) {
    if (!cfg.advance || !isVideo(v) || !onScreen(v)) return;
    if (Date.now() - touchAt < 2500 || sheetOpen() || typing() || document.hidden) return;
    var pager = pagerOf(v);
    if (pager) { movedAt = Date.now(); pager.scrollBy({ top: pager.clientHeight, behavior: 'smooth' }); }
  }
  document.addEventListener('ended', function (e) { advance(e.target); }, true);

  // Fallback for a looping <video>, which never fires "ended": watch for the wrap.
  var lastTime = new WeakMap();
  document.addEventListener('timeupdate', function (e) {
    var v = e.target;
    if (!isVideo(v)) return;
    var prev = lastTime.get(v) || 0;
    lastTime.set(v, v.currentTime);
    if (v.loop && v.duration > 1 && prev > v.duration - 0.6 && v.currentTime < 0.6) advance(v);
  }, true);

  // ---- a quieter page ------------------------------------------------------------
  // Two things, both done by marking elements with an attribute that a style rule hides
  // (nothing is removed, so Facebook's own scripts keep working):
  //
  //  1. Always: Facebook's "use the app" prompts. These are found by their label
  //     ("Open app", "Get app"), read from the text itself because the signed-in site
  //     does not mark them up as buttons. English-only; in other languages they stay.
  //  2. Clear view (a setting): everything that is not the video. This part reads only
  //     structure. For each reel player inside the pager it walks up the tree and hides
  //     the siblings on the way: within the pager, those laid over the video with
  //     something to see in them; outside it, all of them. Other reels and plain pages
  //     in the pager sit in normal flow and are left alone, and so are empty transparent
  //     layers, which is where taps are caught.
  var APP_LABEL = /^(open|get|use)( the)?( facebook)? app$/i, DISMISS_LABEL = /^not now$/i;
  var SKIP = { SCRIPT: 1, STYLE: 1, LINK: 1, META: 1, TITLE: 1, HEAD: 1 };

  function ensureStyle() {
    if (!document.documentElement || document.getElementById('spool-style')) return;
    var style = document.createElement('style');
    style.id = 'spool-style';
    style.textContent = '[' + HIDE + ']{visibility:hidden!important;opacity:0!important;pointer-events:none!important}' +
      '[' + AD + ']{visibility:hidden!important}[' + AD + '="gone"]{display:none!important}';
    (document.head || document.documentElement).appendChild(style);
  }
  function showing(el) {
    var r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0 && r.bottom > 0 && r.top < window.innerHeight;
  }
  // A panel anchored to the bottom of the screen that holds `el`.
  function bottomSheetOf(el) {
    for (var n = el.parentElement; n && n !== document.body; n = n.parentElement) {
      var pos = getComputedStyle(n).position;
      if (pos !== 'fixed' && pos !== 'absolute') continue;
      var r = n.getBoundingClientRect();
      if (r.width >= window.innerWidth * 0.8 && r.height >= window.innerHeight * 0.15 &&
          r.height <= window.innerHeight * 0.8 && r.bottom >= window.innerHeight - 8) return n;
    }
    return null;
  }
  // Elements whose whole visible label matches, found by their text rather than by a
  // button role: on the signed-in site these controls are plain elements.
  function labelled(root, pattern) {
    var found = [], walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT), node;
    while ((node = walker.nextNode())) {
      if (node.nodeValue.length > 40 || !pattern.test(tidyText(node.nodeValue))) continue;
      var el = node.parentElement;
      if (!el) continue;
      // Widen to the whole control: the largest wrapper that still says nothing but
      // this label (text, icon and background together, however deeply it is nested).
      var control = el, said = tidyText(node.nodeValue);
      while (control.parentElement && control.parentElement !== root &&
             tidyText(control.parentElement.textContent) === said) control = control.parentElement;
      if (found.indexOf(control) < 0) found.push(control);
    }
    return found;
  }
  // Text without spacing, separators or Facebook's icon glyphs (private-use characters).
  function tidyText(text) {
    return (text || '').replace(/[:\uFF1A\u00B7\u2022\uE000-\uF8FF]|[\uDB80-\uDBFF][\uDC00-\uDFFF]/g, '')
      .replace(/\s+/g, ' ').trim();
  }
  var dismissing = new WeakMap();
  // Close a prompt the way the page expects if it offers a way; hide it if it lingers.
  function dismiss(sheet) {
    var since = dismissing.get(sheet);
    if (!since) {
      dismissing.set(sheet, Date.now());
      var no = labelled(sheet, DISMISS_LABEL)[0];
      if (no) no.click();
      else if (sheet.matches('[role="dialog"]') && /#$/.test(location.href)) history.back(); // sheets are a "#" history entry
      setTimeout(tidy, 800);
    } else if (Date.now() - since > 700) {
      sheet.setAttribute(HIDE, 'app');
    }
  }
  function hush() {
    var buttons = labelled(document.body, APP_LABEL);
    for (var i = 0; i < buttons.length; i++) {
      var b = buttons[i];
      // Clear view may already have hidden the prompt's container; the page still
      // believes the prompt is open (and holds scrolling) until it is really closed.
      if (b.closest('[' + HIDE + '="app"]') || !showing(b)) continue;
      var sheet = b.closest('[role="dialog"]') || bottomSheetOf(b);
      if (sheet) dismiss(sheet); else b.setAttribute(HIDE, 'app');
    }
  }

  function hasSomethingToSee(el) {
    if ((el.textContent || '').trim()) return true;
    if (el.querySelector('img, svg, canvas, button, input, [role="button"]')) return true;
    var style = getComputedStyle(el);
    return style.backgroundImage !== 'none' ||
      !/^(transparent|rgba\(\d+, \d+, \d+, 0\))$/.test(style.backgroundColor);
  }
  // Is this element drawn on top of the player, as opposed to sitting in the page's flow
  // before or after it (another reel, a page of text)? Three ways it can be: taken out
  // of the flow, a zero-size holder whose contents spill out, or simply overlapping.
  function laidOver(el, box) {
    var pos = getComputedStyle(el).position;
    if (pos === 'absolute' || pos === 'fixed') return true;
    var r = el.getBoundingClientRect();
    if (r.width < 2 || r.height < 2) return true;
    return Math.min(r.right, box.right) - Math.max(r.left, box.left) > 8 &&
      Math.min(r.bottom, box.bottom) - Math.max(r.top, box.top) > 8;
  }
  function clearAround(player) {
    var pager = pagerOf(player);
    if (!pager) return;
    var inPager = true, box = player.getBoundingClientRect();
    for (var n = player; n && n !== document.body; n = n.parentElement) {
      var parent = n.parentElement;
      if (!parent) break;
      if (n === pager) inPager = false;
      for (var i = 0; i < parent.children.length; i++) {
        var s = parent.children[i];
        if (s === n || SKIP[s.tagName] || s.hasAttribute(HIDE) || s.id === 'spool-style' || s === note) continue;
        if (s.matches(MEDIA) || s.querySelector(MEDIA)) continue;
        if (inPager && !(laidOver(s, box) && hasSomethingToSee(s))) continue;
        s.setAttribute(HIDE, 'clear');
      }
    }
  }
  function clearView() {
    var players = document.querySelectorAll(MEDIA);
    for (var i = 0; i < players.length; i++) {
      var p = players[i];
      // A <video> inside Facebook's player element is covered by that element's turn.
      if (isVideo(p) && p.parentElement && p.parentElement.closest('[data-video-id]')) continue;
      if (p.closest('[' + AD + ']')) continue; // an ad is dealt with as a whole
      clearAround(p);
    }
  }
  function restoreView() {
    var hidden = document.querySelectorAll('[' + HIDE + '="clear"]');
    for (var i = 0; i < hidden.length; i++) hidden[i].removeAttribute(HIDE);
  }
  // ---- sponsored reels ------------------------------------------------------------
  // An ad is a reel like any other in the pager, marked only by a small label: "Ad"
  // beside a megaphone on the signed-in reel viewer (seen 26 December 2026), "Sponsored"
  // on other Facebook surfaces. English; in other languages ads are not recognised.
  //
  // A marked ad is taken out of the list (display: none), so the reels either side of it
  // sit next to each other and it is never arrived at. Both Facebook players decide what
  // plays by which reel is on screen, not by counting, and carry on correctly (checked
  // live on both, 26 December 2026). If the list does not close up when a box is taken
  // out (a layout that places reels by position), the ad is put back, blanked and kept
  // silent, with a line saying to keep scrolling. Nothing here scrolls for the viewer.
  var SPONSORED = /^(ad|sponsored)$/i, GONE = 'gone', KEPT = 'kept';
  // The reel's own box: the tallest ancestor that is still about one screen high.
  function slideOf(player, pager) {
    var n = player, limit = pager.clientHeight * 1.5;
    while (n.parentElement && n.parentElement !== pager && n.parentElement.offsetHeight <= limit) n = n.parentElement;
    return n;
  }
  function isSponsored(slide) {
    var walker = document.createTreeWalker(slide, NodeFilter.SHOW_TEXT), node;
    while ((node = walker.nextNode())) {
      // The whole text of a small label, not a word inside a caption or a name.
      if (node.nodeValue.length <= 40 && SPONSORED.test(tidyText(node.nodeValue))) return true;
    }
    return false;
  }
  // How many different reels an element holds. A real reel box holds one, sometimes
  // with a small preview of another beside it (seen on the first reel, signed out):
  // with fullSize, players much narrower than the box are left out of the count.
  function reelsIn(el, fullSize) {
    var least = fullSize ? el.offsetWidth * 0.6 : 0, i;
    var tagged = el.querySelectorAll('[data-video-id]'), ids = [];
    for (i = 0; i < tagged.length; i++) {
      var id = tagged[i].getAttribute('data-video-id');
      if (tagged[i].offsetWidth >= least && ids.indexOf(id) < 0) ids.push(id);
    }
    if (tagged.length) return ids.length;
    var videos = el.querySelectorAll('video'), count = 0;
    for (i = 0; i < videos.length; i++) if (videos[i].offsetWidth >= least) count++;
    return count;
  }
  // What each removed box held when it was taken out. A box out of the list has no
  // sizes to go by, so "has it grown into several reels?" is asked of the plain count.
  var heldThen = new WeakMap();
  function scrollerOf(el) {
    for (var n = el.parentElement; n; n = n.parentElement) {
      var snap = getComputedStyle(n).scrollSnapType;
      if (snap && snap.indexOf('y') === 0) return n;
    }
    return null;
  }
  // Takes an ad out of the list without moving what the viewer is looking at.
  function remove(ad) {
    var pager = scrollerOf(ad), height = ad.offsetHeight;
    if (!pager || height < 100) { ad.setAttribute(AD, KEPT); return; }
    var before = pager.scrollTop, length = pager.scrollHeight;
    // Started above the top of the screen: what is on screen now comes after it.
    var above = ad.getBoundingClientRect().top < pager.getBoundingClientRect().top - 1;
    ad.setAttribute(AD, GONE);
    if (pager.scrollHeight > length - height / 2) { ad.setAttribute(AD, KEPT); return; } // did not close up
    // Unless the browser has already kept the view still, do it here.
    if (above && Math.abs(pager.scrollTop - before) < height / 2) moveTo(pager, Math.max(0, before - height));
  }
  // Puts a box back, again without moving the view. A hidden box has no place on screen,
  // so "above" is read from the order of the list.
  function restore(ad) {
    var was = ad.getAttribute(AD);
    if (was !== GONE) { ad.removeAttribute(AD); return; }
    var pager = scrollerOf(ad), before = pager ? pager.scrollTop : 0, above = false;
    if (pager) {
      var top = pager.getBoundingClientRect().top;
      for (var n = ad.nextElementSibling; n; n = n.nextElementSibling) {
        if (n.offsetHeight < 100) continue;
        above = n.getBoundingClientRect().top <= top + 1; // the next reel is at or above the top
        break;
      }
    }
    ad.removeAttribute(AD);
    var height = ad.offsetHeight;
    if (pager && above && Math.abs(pager.scrollTop - before) < height / 2) moveTo(pager, before + height);
  }
  function markAds() {
    var players = document.querySelectorAll(MEDIA), lists = [], i, j;
    // A box Facebook has reused for an ordinary reel, or one that turned out to be the
    // whole list while only one reel was loaded, comes back first. One Facebook has
    // merely emptied stays out: put back, it would be a blank page in the list.
    var marked = document.querySelectorAll('[' + AD + ']');
    for (i = 0; i < marked.length; i++) {
      var holds = reelsIn(marked[i]);
      if (holds > (heldThen.get(marked[i]) || 1) || (holds >= 1 && !isSponsored(marked[i]))) restore(marked[i]);
    }
    for (i = 0; i < players.length; i++) {
      var pager = pagerOf(players[i]);
      if (!pager) continue;
      // Every box in the same list as this reel, so image ads without a player count too.
      var list = slideOf(players[i], pager).parentElement;
      if (!list || lists.indexOf(list) >= 0) continue;
      lists.push(list);
      for (j = 0; j < list.children.length; j++) {
        var box = list.children[j];
        if (SKIP[box.tagName] || box.hasAttribute(AD) || box.offsetHeight < 100) continue;
        if (reelsIn(box, true) <= 1 && isSponsored(box)) {
          heldThen.set(box, reelsIn(box));
          remove(box);
        }
      }
    }
    noteAd();
  }
  function unmarkAds() {
    var ads = document.querySelectorAll('[' + AD + ']');
    for (var i = 0; i < ads.length; i++) restore(ads[i]);
    noteAd();
  }
  // The line shown over an ad that could not be taken out, while it fills the screen.
  var note = null;
  function noteAd() {
    var kept = document.querySelectorAll('[' + AD + '="' + KEPT + '"]'), mid = window.innerHeight / 2, on = false;
    for (var i = 0; i < kept.length && !on; i++) {
      var r = kept[i].getBoundingClientRect();
      on = r.height > 100 && r.top < mid && r.bottom > mid;
    }
    if (on && !note) {
      note = document.createElement('div');
      note.setAttribute('data-spool-note', '');
      note.textContent = 'Ad hidden \u00b7 keep scrolling';
      note.style.cssText = 'position:fixed;left:0;right:0;top:50%;transform:translateY(-50%);z-index:2147483647;' +
        'text-align:center;color:rgba(255,255,255,.62);font:500 15px/1.4 system-ui,sans-serif;pointer-events:none';
    }
    if (on && document.body && note.parentNode !== document.body) document.body.appendChild(note);
    if (!on && note && note.parentNode) note.parentNode.removeChild(note);
  }
  // ---- keeping the place -----------------------------------------------------------
  // Reported from a phone, signed in, 26 December 2026: with ads taken out, the view
  // sometimes jumps back three or four reels while scrolling. Not reproduced signed out
  // (that list stops after seven reels), so the cause is unconfirmed. The likeliest is
  // that Facebook changes its list (dropping reels far behind, adding new ones) while
  // reckoning one page per box, which a removed ad no longer is. So: whenever the list
  // itself changes, the reel that was on screen is put back where it was if it has moved
  // by whole pages. What happened goes to the Diagnostics log either way, along with any
  // sudden move of more than a page. Facebook's own scroll functions are left untouched.
  var place = null; // { el: the reel's box, list, pager, off: its top within the pager, id }
  function topIn(el, pager) { return el.getBoundingClientRect().top - pager.getBoundingClientRect().top; }
  function pagesOf(px, pager) { return Math.round(px / pager.clientHeight * 10) / 10; }
  function findPlace() {
    var players = document.querySelectorAll(MEDIA);
    for (var i = 0; i < players.length; i++) {
      if (!onScreen(players[i])) continue;
      var pager = pagerOf(players[i]);
      if (!pager) continue;
      var el = slideOf(players[i], pager), tagged = el.querySelector('[data-video-id]');
      return { el: el, list: el.parentElement, pager: pager, off: topIn(el, pager),
               id: tagged ? tagged.getAttribute('data-video-id') : '' };
    }
    return null;
  }
  function notePlace() {
    if (place && place.el.isConnected && place.pager.isConnected && onScreen(place.el)) {
      place.off = topIn(place.el, place.pager);
    } else {
      place = findPlace() || place;
    }
  }
  // After a change to the list: is the reel that was on screen still where it was?
  // Returns how many pages it had to be moved back by.
  function keepPlace() {
    if (!place || !place.pager.isConnected) { place = null; return 0; }
    var el = place.el, pager = place.pager;
    if (!el.isConnected && /^\d+$/.test(place.id)) { // the same reel in a new box
      var again = pager.querySelector('[data-video-id="' + place.id + '"]');
      el = again ? slideOf(again, pager) : el;
    }
    if (!el.isConnected || el.offsetHeight < 100) { place = null; return 0; }
    var pages = Math.round((topIn(el, pager) - place.off) / pager.clientHeight);
    if (pages) moveTo(pager, pager.scrollTop + pages * pager.clientHeight);
    place = { el: el, list: el.parentElement, pager: pager, off: topIn(el, pager), id: place.id };
    return pages;
  }
  function onListChange(records) {
    if (!place) return;
    var added = 0, removed = 0, ads = 0, inList = false, i, j;
    for (i = 0; i < records.length; i++) {
      var t = records[i].target;
      // The list, or a box between it and the pager (where a spacer would go).
      if (t !== place.list && !(place.pager.contains(t) && t.contains(place.list))) continue;
      if (t === place.list) inList = true;
      added += records[i].addedNodes.length;
      var gone = records[i].removedNodes;
      removed += gone.length;
      for (j = 0; j < gone.length; j++) {
        if (gone[j].nodeType === 1 && gone[j].getAttribute(AD) === GONE) ads++;
      }
    }
    if (!added && !removed) return;
    var top = place.pager.scrollTop;
    try { if (cfg.skipAds) markAds(); } catch (e) { /* the tidy pass will try again */ }
    var pages = keepPlace();
    if (inList || pages) {
      tell('list +' + added + ' -' + removed + (ads ? ' (' + ads + ' removed ads)' : '') +
           ' at page ' + pagesOf(top, place ? place.pager : document.documentElement) +
           (pages ? ', reel on screen moved ' + pages + ' pages, put back' : ', nothing moved'));
    }
  }
  // Sudden moves, whoever made them.
  var lastTop = null, lastPager = null;
  function watchJump(pager) {
    var top = pager.scrollTop, now = Date.now();
    if (pager === lastPager && lastTop !== null && Math.abs(top - lastTop) >= pager.clientHeight * 1.5) {
      tell('jump from page ' + pagesOf(lastTop, pager) + ' to ' + pagesOf(top, pager) +
           ', touch ' + (touchAt ? now - touchAt : -1) + ' ms ago' +
           (now - movedAt < 400 ? ', moved by Spool' : ''));
    }
    lastTop = top; lastPager = pager;
  }
  // Scroll events do not bubble, but they can be caught on the way down.
  var scrollTimer = 0;
  document.addEventListener('scroll', function (e) {
    notePlace();
    if (place && e.target === place.pager) watchJump(place.pager);
    if (scrollTimer) return;
    scrollTimer = setTimeout(function () {
      scrollTimer = 0;
      if (cfg.skipAds) noteAd();
      // Facebook can start a reel while it is still below the middle of the screen
      // (seen live: started 15 px short of it), before it counts as the reel on screen.
      var v = currentVideo();
      if (v) giveSound(v);
      sendTime(v, false);
    }, 60);
  }, true);

  var tidyTimer = 0;
  function tidy() {
    tidyTimer = 0;
    if (!document.body) return;
    ensureStyle();
    try {
      hush();
      if (cfg.skipAds) markAds();
      if (cfg.clean) clearView();
      notePlace();
    } catch (e) { /* a page shape this was not written for: leave it as it is */ }
  }
  function tidySoon() { if (!tidyTimer) tidyTimer = setTimeout(tidy, 150); }
  // Facebook builds the page piece by piece and adds each reel as it nears the screen.
  new MutationObserver(function (records) {
    try { onListChange(records); } catch (e) { /* tidying still runs */ }
    tidySoon();
  }).observe(document, { childList: true, subtree: true });
  tidySoon();

  // ---- page report: what did Facebook actually render? ---------------------------
  // Sent once per page load, as soon as a reel has decoded or after a generous wait.
  // The app uses it to find an address that shows reels, and for its diagnostics.
  function srcKind(v) {
    var s = v.currentSrc || v.src || '';
    if (!s) return 'none';
    var m = /^([a-z]+):(?:\/\/([^\/?#]+))?/i.exec(s);
    if (!m) return '?';
    return m[1].toLowerCase() === 'https' ? 'https://' + m[2] : m[1].toLowerCase() + ':';
  }
  function describe() {
    var vids = document.querySelectorAll('video'), list = [], body = document.body;
    for (var i = 0; i < vids.length && i < 4; i++) {
      var v = vids[i], r = v.getBoundingClientRect();
      list.push({
        on: onScreen(v), w: v.videoWidth, h: v.videoHeight, rs: v.readyState, ns: v.networkState,
        paused: v.paused, muted: v.muted, t: Math.round(v.currentTime || 0),
        d: isFinite(v.duration) ? Math.round(v.duration) : 0, err: v.error ? v.error.code : 0,
        src: srcKind(v), file: isFile(fileOf(v)),
        box: [Math.round(r.left), Math.round(r.top), Math.round(r.width), Math.round(r.height)]
      });
    }
    var cur = currentVideo();
    return {
      url: location.href, title: document.title.slice(0, 80), ready: document.readyState,
      text: body ? body.innerText.length : -1, nodes: document.getElementsByTagName('*').length,
      videos: vids.length, list: list, pager: !!(cur && pagerOf(cur)), dialog: sheetOpen(),
      players: document.querySelectorAll('[data-video-id]').length,
      parts: document.querySelectorAll('[data-mcomponent]').length,
      bg: body ? getComputedStyle(body).backgroundColor : '', vw: window.innerWidth,
      vh: window.innerHeight, hidden: document.hidden,
      size: document.documentElement ? document.documentElement.outerHTML.length : 0,
      hints: hints, clean: cfg.clean,
      cleared: document.querySelectorAll('[' + HIDE + '="clear"]').length,
      prompts: document.querySelectorAll('[' + HIDE + '="app"]').length,
      skipAds: cfg.skipAds, ads: document.querySelectorAll('[' + AD + ']').length,
      adsGone: document.querySelectorAll('[' + AD + '="gone"]').length
    };
  }
  // Ids of reels or videos mentioned anywhere in the page, to start a reel feed from.
  function findIds() {
    var ids = [], m, i;
    // Reels first, from the players themselves; then anything the markup mentions.
    var players = document.querySelectorAll('[data-video-id][data-is-reels="true"], [data-video-id]');
    for (i = 0; i < players.length && ids.length < 5; i++) {
      var id = players[i].getAttribute('data-video-id');
      if (/^\d{6,25}$/.test(id) && ids.indexOf(id) < 0) ids.push(id);
    }
    var html = document.documentElement ? document.documentElement.innerHTML : '';
    var patterns = [
      /\\?\/reel\\?\/(\d{6,25})/g, /fullscreen_video\\?\/(\d{6,25})/g,
      /video[_-]?id\\?"?\s*[:=]\s*\\?"?(\d{6,25})/gi,
      /\\?\/videos\\?\/(\d{6,25})/g, /[?&;]v=(\d{6,25})/g
    ];
    for (i = 0; i < patterns.length; i++) {
      while (ids.length < 5 && (m = patterns[i].exec(html))) if (ids.indexOf(m[1]) < 0) ids.push(m[1]);
    }
    return ids;
  }
  // What the page (and Facebook's servers, through client hints) is told about the device.
  var hints = '';
  try {
    navigator.userAgentData.getHighEntropyValues(['model', 'platformVersion']).then(function (h) {
      hints = 'model="' + h.model + '" platform=' + h.platform + ' ' + h.platformVersion +
        ' mobile=' + h.mobile + ' brands=' + (h.brands || []).map(function (b) { return b.brand; }).join('/');
    }, function () { hints = 'unavailable'; });
  } catch (e) { hints = 'unsupported'; }
  var startedAt = Date.now(), loadedAt = 0, reported = false;
  window.addEventListener('load', function () { loadedAt = Date.now(); });
  var watch = setInterval(function () {
    var v = currentVideo(), ok = !!v && v.videoWidth > 0;
    var late = (loadedAt && Date.now() - loadedAt > 8000) || Date.now() - startedAt > 25000;
    if (reported || !(ok || late)) { if (reported) clearInterval(watch); return; }
    reported = true;
    clearInterval(watch);
    var d = describe();
    d.t = 'page'; d.ok = ok; d.ms = Date.now() - startedAt;
    d.ids = findIds();
    send(d);
  }, 500);

  // ---- control surface for the app ----------------------------------------------
  // The site restarts the active reel the moment it sees a "pause" event it did not
  // cause (measured: play() follows within a few milliseconds). So while the app has
  // parked a reel, its pause events are kept from the site's listeners.
  var parked = null, parking = false;
  document.addEventListener('pause', function (e) {
    if (parking && e.target === parked) e.stopImmediatePropagation();
  }, true);
  window.__spool = {
    background: function () {
      var v = currentVideo();
      if (v && !v.paused) { parked = v; parking = true; v.pause(); }
    },
    foreground: function () {
      var v = parked;
      parked = null;
      parking = false;
      if (v && v.paused && document.contains(v) && onScreen(v)) {
        var p = v.play();
        if (p && p.catch) p.catch(function () { /* the site will offer its own play button */ });
      }
    },
    set: function (next) {
      var hadSound = cfg.sound, wasCasting = cfg.casting, wasClean = cfg.clean;
      for (var k in next) if (Object.prototype.hasOwnProperty.call(next, k)) cfg[k] = !!next[k];
      if (wasClean && !cfg.clean) restoreView();
      if (!cfg.skipAds) unmarkAds();
      tidy();
      if (cfg.sound && !hadSound) userMuted = false; // turning sound back on is a fresh start
      if (cfg.casting && !wasCasting) announced = '';
      var v = currentVideo();
      if (v) { giveSound(v); announce(v); }
      sendTime(v, true);
    },
    state: function () {
      return {
        sound: cfg.sound, advance: cfg.advance, casting: cfg.casting, clean: cfg.clean,
        userMuted: userMuted, sheet: sheetOpen()
      };
    },
    describe: describe,
    ids: findIds,
    seek: seek,
    // The reel on screen, for the save button: its video file (as for casting) and the
    // id Facebook gives it where it gives one. An ad has neither.
    current: function () {
      var v = currentVideo(), file = '', id = '';
      if (v && !v.closest('[' + AD + ']')) {
        file = fileOf(v);
        var named = v.closest('[data-video-id]');
        id = named ? named.getAttribute('data-video-id') || '' : '';
      }
      return { file: isFile(file) ? file : '', id: /^\d{5,24}$/.test(id) ? id : '' };
    }
  };

  // When injected after the page has started (older WebViews), catch up.
  var now = currentVideo();
  if (now) giveSound(now);
})();
