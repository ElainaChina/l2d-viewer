// 小艾 · Live2D 舞台
// 只做一件事：把一套 Cubism 模型渲染到透明画布上，并且让它「活着」——
// 头部轻摆、定时眨眼、被点有反应、睡觉会闭眼低头。
// 所有参数写入集中在这一个 ticker 里，避免动作/眨眼/呼吸互相覆盖。
(function () {
  'use strict';
  var errBox = document.getElementById('err');
  var fatal = false;

  function fail(e) {
    fatal = true;
    var msg = 'ERR ' + ((e && (e.message || e.type)) || e);
    if (errBox) { errBox.style.display = 'block'; errBox.textContent = msg + '\n' + (e && e.stack ? String(e.stack).slice(0, 600) : ''); }
    try { document.title = msg; } catch (_) {}
  }
  window.onerror = function (m, s, l, c, e) { fail(e || m); return false; };
  window.onunhandledrejection = function (ev) { fail(ev && ev.reason); };

  var query = new URLSearchParams(location.search);
  var modelUrl = query.get('m');
  // 显示器用的两个旋钮：渲染分辨率、抗锯齿。桌宠里固定 2 / 关。
  // res<=0 表示跟随屏幕：一定用网页自己的 devicePixelRatio，别用安卓的 density（两者会差很大）
  var RES = parseFloat(query.get('res') || '0');
  if (!(RES > 0)) RES = window.devicePixelRatio || 1;
  var AA = query.get('aa') === '1';
  // native=1：一个模型像素就占一个屏幕物理像素，不做多余的放大（最清晰）
  var NATIVE = query.get('native') === '1';
  var CAP = parseInt(query.get('cap') || '0', 10) || 0;
  if (!modelUrl) { fail('缺少模型路径'); return; }

  var app = null, world = null, view = { k: 1, x: 0, y: 0 }, zoomTip = null, zoomTimer = 0;
  var model = null, t = 0, blinkWait = 2.0, blinkT = -1, sleeping = false, happyT = -1, busy = false;

  function core() { return model && model.internalModel && model.internalModel.coreModel; }
  function set(id, v) { try { core().setParameterValueById(id, v); } catch (_) {} }

  function applyView() {
    if (!world) return;
    world.scale.set(view.k);
    world.position.set(view.x, view.y);
    if (zoomTip) {
      zoomTip.textContent = view.k.toFixed(2) + 'x';
      zoomTip.style.opacity = '1';
      clearTimeout(zoomTimer);
      zoomTimer = setTimeout(function () { zoomTip.style.opacity = '0'; }, 1100);
    }
  }

  function resetView() { view.k = 1; view.x = 0; view.y = 0; applyView(); }

  function zoomAt(cx, cy, k2) {
    var k1 = view.k;
    k2 = Math.max(0.2, Math.min(8, k2));
    if (k2 === k1) return;
    // 让 (cx,cy) 这个点在屏幕上不动
    view.x = cx - (cx - view.x) * (k2 / k1);
    view.y = cy - (cy - view.y) * (k2 / k1);
    view.k = k2;
    applyView();
  }

  function installView() {
    var el = app.view;
    el.style.touchAction = 'none';
    var pts = {}, lastMid = null, lastDist = 0, lastTap = 0;

    function mid(list) {
      var x = 0, y = 0;
      for (var i = 0; i < list.length; i++) { x += list[i].x; y += list[i].y; }
      return { x: x / list.length, y: y / list.length };
    }
    function dist(list) {
      var dx = list[0].x - list[1].x, dy = list[0].y - list[1].y;
      return Math.sqrt(dx * dx + dy * dy) || 1;
    }
    function list() { return Object.keys(pts).map(function (k) { return pts[k]; }); }

    el.addEventListener('pointerdown', function (e) {
      pts[e.pointerId] = { x: e.clientX, y: e.clientY };
      try { el.setPointerCapture(e.pointerId); } catch (_) {}
      var l = list();
      if (l.length === 2) { lastDist = dist(l); lastMid = mid(l); }
      if (l.length === 1) {
        var now = Date.now();
        if (now - lastTap < 300) { resetView(); lastTap = 0; } else { lastTap = now; }
      }
    });

    el.addEventListener('pointermove', function (e) {
      var p = pts[e.pointerId];
      if (!p) return;
      p.x = e.clientX; p.y = e.clientY;
      var l = list();
      if (l.length === 1) {
        // 单指拖动 = 平移
        view.x += (e.movementX || 0);
        view.y += (e.movementY || 0);
        applyView();
      } else if (l.length >= 2) {
        var d = dist(l), m = mid(l);
        if (lastDist > 0) {
          view.x += m.x - lastMid.x;
          view.y += m.y - lastMid.y;
          applyView();
          zoomAt(m.x, m.y, view.k * (d / lastDist));
        }
        lastDist = d; lastMid = m;
      }
    });

    function up(e) {
      delete pts[e.pointerId];
      var l = list();
      lastDist = l.length >= 2 ? dist(l) : 0;
      lastMid = l.length ? mid(l) : null;
    }
    el.addEventListener('pointerup', up);
    el.addEventListener('pointercancel', up);
    el.addEventListener('wheel', function (e) {
      e.preventDefault();
      zoomAt(e.clientX, e.clientY, view.k * (e.deltaY < 0 ? 1.12 : 1 / 1.12));
    }, { passive: false });
  }

  function fit() {
    if (!model || !app) return;
    var w = app.screen.width, h = app.screen.height;
    var im = model.internalModel || {};
    var mw = im.width || model.width || 0, mh = im.height || model.height || 0;
    if (!mw || !mh) {
      var b = null; try { b = model.getLocalBounds(); } catch (_) {}
      mw = (b && b.width) || 1; mh = (b && b.height) || 1;
    }
    // 高优先：撑满高度；太宽就按宽度收
    var s = Math.min(h / mh * 0.98, w / mw * 0.98);
    // 清晰优先：放大倍数封顶在 1 模型像素 = 1 设备像素
    if (NATIVE) s = Math.min(s, 1 / RES);
    if (!isFinite(s) || s <= 0) s = 1;
    model.scale.set(s);
    try { model.anchor.set(0.5, 1); } catch (_) { model.pivot.set(mw / 2, mh); }
    model.position.set(w / 2, h);
  }

  function boot() {
    try {
      // mipmap 在部分安卓 WebView 上会把贴图搞成不完整纹理（一整片黑），桌宠尺寸用不上它
      try {
        if (PIXI.MIPMAP_MODES) PIXI.settings.MIPMAP_TEXTURES = PIXI.MIPMAP_MODES.OFF;
        else if (PIXI.MIPMAP_MODES === undefined && PIXI.settings) PIXI.settings.MIPMAP_TEXTURES = 0;
      } catch (_) {}
      PIXI.live2d.Live2DModel.registerTicker(PIXI.Ticker);
      app = new PIXI.Application({
        backgroundAlpha: 0,
        antialias: AA,
        autoStart: true,
        resizeTo: window,
        resolution: RES,
        powerPreference: 'high-performance',
      });
      document.body.appendChild(app.view);
    } catch (e) { fail(e); return; }

    PIXI.live2d.Live2DModel.from(modelUrl, { autoInteract: false }).then(function (m) {
      model = m;
      world = new PIXI.Container();
      app.stage.addChild(world);
      world.addChild(model);
      fit();
      // 贴图是黑块的最大嫌疑：模型能画说明网格没问题，颜色全靠这几张图
      try {
        var good = 0, tot = 0, sizes = [];
        (model.textures || []).forEach(function (tx) {
          tot++;
          if (tx && tx.valid) {
            good++;
            if (tx.baseTexture) sizes.push((tx.baseTexture.realWidth || 0) + 'x' + (tx.baseTexture.realHeight || 0));
          }
        });
        var size = sizes.join(' ');
        var gl = 'WebGL?';
        try { gl = (app.renderer.context.webGLVersion === 2) ? 'WebGL2' : 'WebGL1'; } catch (_) {}
        // 关键自检：画布后备像素 vs 屏幕物理像素。前者明显小 → 画面被浏览器放大，怎么调都糊
        var cv = app.view, bb = cv.width + 'x' + cv.height;
        var css = Math.round(cv.clientWidth) + 'x' + Math.round(cv.clientHeight);
        var scr = (Math.round(window.innerWidth * (window.devicePixelRatio || 1))) + 'x'
                + (Math.round(window.innerHeight * (window.devicePixelRatio || 1)));
        console.log('L2DSTAT 贴图 ' + good + '/' + tot + ' 有效' + (size ? ' · ' + size : '')
                + ' · ' + gl + ' · 画布 ' + bb + ' / 屏幕 ' + scr + ' / dpr ' + (window.devicePixelRatio || 1).toFixed(2)
                + ' / res ' + RES.toFixed(2) + ' / 贴图上限 ' + (CAP ? CAP : '原始'));
        if (good < tot) console.log('L2DWARN 贴图没加载成功 ' + (tot - good) + '/' + tot + '，模型会变成黑影');
      } catch (_) {}
      installView();
      zoomTip = document.createElement('div');
      zoomTip.style.cssText = 'position:fixed;right:10px;bottom:16px;color:#fff;background:rgba(0,0,0,.55);'
        + 'font:12px/1.4 sans-serif;padding:3px 8px;border-radius:9px;opacity:0;transition:opacity .25s;pointer-events:none;';
      document.body.appendChild(zoomTip);
      window.addEventListener('resize', function () { try { app.renderer.resize(window.innerWidth, window.innerHeight); } catch (_) {} fit(); });
      document.title = 'OK';
      app.ticker.add(tick);
    }).catch(fail);
  }

  function tick() {
    if (!model || fatal) return;
    var dt = Math.min((app.ticker.deltaMS || 16) / 1000, 0.1);
    t += dt;

    // 头部轻摆 + 身体微晃（睡着时低头、幅度变小）
    var k = (sleeping ? 0.35 : 1) * (busy ? 0.55 : 1);
    set('ParamAngleX', Math.sin(t * 0.55) * 7 * k);
    set('ParamAngleY', (sleeping ? -6 : Math.sin(t * 0.41) * 5) - (busy ? 3 : 0));
    set('ParamAngleZ', Math.sin(t * 0.23) * 1.5 * k);
    set('ParamBodyAngleX', Math.sin(t * 0.55) * 2.2 * k);
    if (happyT > 0) {
      happyT -= dt;
      set('ParamAngleZ', Math.sin(t * 18) * 5);
      if (happyT <= 0) set('ParamAngleZ', 0);
    }

    // 眨眼：睡着常闭；醒着每 2.5–6 秒眨一次，单次 160ms
    if (sleeping) {
      set('ParamEyeLOpen', 0); set('ParamEyeROpen', 0);
    } else if (blinkT >= 0) {
      blinkT += dt;
      var p = blinkT / 0.16;
      var open = p < 0.45 ? 1 - p / 0.45 : Math.min(1, (p - 0.45) / 0.35);
      set('ParamEyeLOpen', open); set('ParamEyeROpen', open);
      if (p >= 0.8) { blinkT = -1; set('ParamEyeLOpen', 1); set('ParamEyeROpen', 1); }
    } else {
      set('ParamEyeLOpen', 1); set('ParamEyeROpen', 1);
      blinkWait -= dt;
      if (blinkWait <= 0) { blinkT = 0; blinkWait = 2.5 + Math.random() * 3.5; }
    }
  }

  window.pet = {
    // 被点：优先播模型自带的动作（任意非 Idle 组），没有就晃一下
    tap: function () {
      if (!model) return;
      try {
        var mm = model.internalModel.motionManager || {};
        var defs = mm.definitions || mm.groups || {};
        var groups = Object.keys(defs).filter(function (g) { return !/^idle$/i.test(g) && defs[g] && defs[g].length; });
        if (groups.length) {
          var g = groups[Math.floor(Math.random() * groups.length)];
          model.motion(g, 0, (PIXI.live2d.MotionPriority && PIXI.live2d.MotionPriority.NORMAL) || 2);
        } else {
          happyT = 0.6;
        }
      } catch (e) { happyT = 0.6; }
    },
    // 睡觉开关
    sleep: function (on) {
      sleeping = !!on;
      if (!sleeping) { blinkWait = 1.2; }
      try { if (!sleeping && model) model.motion('Idle', 0, 1); } catch (_) {}
    },
    // 小艾在忙着生成：头低一点，晃得小一点
    busy: function (b) { busy = !!b; },
    reset: function () { resetView(); },
    // 只换状态（留给以后接表情）
    state: function (s) { sleeping = (s === 'sleep'); },
  };

  boot();
})();
