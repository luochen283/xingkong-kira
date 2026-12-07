/**
 * NATIONAL PLANETARIUM — Mobile Deep Sky Ticket UI
 *
 * 核心模块架构：
 * 0. StellarCatalogLib：天文视星等 (Apparent Magnitude) + 哈佛光谱色库 + 标准星图注册库（原版星体与星芒渲染）
 * 1. TicketGeometryRenderer：主票外框与左侧倾斜副票齿孔几何渲染器
 * 2. StubDrawerController：左侧倾斜副票目录抽屉（支持插件动态挂载章节/子菜单 & 独立联票模板 SubTicketTemplate）
 * 3. GlassSheetController：毛玻璃全时段自由推拉调节与卡片槽位挂载控制器（观察窗开启期间亦不锁定手柄）
 * 4. FrostObservationController：有机擦雾渐变 -> 透明态显现切角矩形观察窗 + 二阶弹簧升降避让物理引擎
 * 5. StarfieldEngine：星系群密度与局部星云着色、右上角微星群留白平衡、深空卷轴渲染引擎
 */

const CONFIG = {
  GLASS: {
    RATIO_HALF: 56,
    RATIO_FULL: 84,
    MIN_RATIO: 44,
    MAX_RATIO: 85,
    SNAP_THRESHOLD: 65
  },
  FROST: {
    DETECT_WINDOW_MS: 1100,
    REQUIRED_WIPE_DIST: 420,
    BRUSH_DAMPING: 0.28,
    CLARITY_LERP_SPEED: 2.2,
    AWAKENING_SPEED: 0.76,
    STAY_DURATION_MS: 8500,
    REFOG_CLARITY_SPEED: 0.38,
    REFOG_CLOSE_SPEED: 0.44,
    MIN_COMMIT_CLARITY: 0.42,
    WINDOW_HEIGHT: 126,
    AVOID_SAFETY_GAP: 14,
    VIEWPORT_PAD_TOP: 12,
    CARD_STACK_GAP: 10
  },
  SKY: {
    ACTIVE_SPRING: 0.22,
    IDLE_SPRING: 0.09
  }
};

/* =========================================================================
   模块 0A：PlanetariumCacheHub (移动端多级页面与静态纹理缓存中枢)
   - 预烘焙 128x128 静态纸纹 DataURI，彻底取代全屏实时 SVG feTurbulence + mix-blend-mode
   - 内存 + 安全会话级视图状态缓存（毛玻璃停靠比例、当前星图与归一化视差坐标）
   ========================================================================= */
const PlanetariumCacheHub = {
  _grainDataUrl: null,
  _memState: new Map(),

  releaseCanvas(canvas) {
    if (canvas && typeof canvas.width === 'number') {
      canvas.width = 0;
      canvas.height = 0;
    }
  },

  canvasBytes(canvas) {
    if (!canvas || !canvas.width || !canvas.height) return 0;
    return canvas.width * canvas.height * 4;
  },

  normalizeTier(tier) {
    if (tier === 'fluent') return 'fluent';
    if (tier === 'extreme') return 'extreme';
    return 'ultra';
  },

  getRenderTier() {
    return this.normalizeTier(this.getState('renderTier', 'ultra'));
  },

  setRenderTier(tier) {
    const normalized = this.normalizeTier(tier);
    this.setState('renderTier', normalized);
    if (document.documentElement) {
      document.documentElement.dataset.renderTier = normalized;
    }
    return normalized;
  },

  getPaperGrainEnabled() {
    return this.getState('paperGrain', true) !== false;
  },

  setPaperGrainEnabled(enabled) {
    const flag = Boolean(enabled);
    this.setState('paperGrain', flag);
    if (document.documentElement) {
      document.documentElement.dataset.paperGrain = flag ? 'on' : 'off';
    }
    return flag;
  },

  getIdleSleepEnabled() {
    const saved = this.getState('idleAutoSleep', null);
    if (typeof saved === 'boolean') return saved;
    return this.getRenderTier() === 'fluent';
  },

  setIdleSleepEnabled(enabled) {
    const flag = Boolean(enabled);
    this.setState('idleAutoSleep', flag);
    return flag;
  },

  getPeepholeEnabled() {
    return this.getState('peepholeEnabled', true) !== false;
  },

  setPeepholeEnabled(enabled) {
    const flag = Boolean(enabled);
    this.setState('peepholeEnabled', flag);
    return flag;
  },

  getPeepholeStayMs() {
    const saved = Number(this.getState('peepholeStayMs', CONFIG.FROST.STAY_DURATION_MS));
    if (!Number.isFinite(saved)) return CONFIG.FROST.STAY_DURATION_MS;
    return Math.max(3000, Math.min(20000, Math.round(saved)));
  },

  setPeepholeStayMs(ms) {
    const clamped = Math.max(3000, Math.min(20000, Math.round(Number(ms) || CONFIG.FROST.STAY_DURATION_MS)));
    this.setState('peepholeStayMs', clamped);
    return clamped;
  },

  ensurePaperGrainInstalled() {
    if (this._grainDataUrl) return this._grainDataUrl;
    const size = 128;
    const c = document.createElement('canvas');
    c.width = size;
    c.height = size;
    const ctx = c.getContext('2d');
    const img = ctx.createImageData(size, size);
    const data = img.data;
    let seed = 20261121;
    const nextRand = () => {
      seed = (seed * 16807) % 2147483647;
      return (seed - 1) / 2147483646;
    };

    for (let i = 0; i < data.length; i += 4) {
      const r = nextRand();
      if (r > 0.62) {
        const bright = r > 0.84;
        data[i] = bright ? 214 : 10;
        data[i + 1] = bright ? 228 : 14;
        data[i + 2] = bright ? 248 : 26;
        data[i + 3] = bright ? Math.round((r - 0.84) * 58) : Math.round((r - 0.62) * 44);
      } else {
        data[i + 3] = 0;
      }
    }
    ctx.putImageData(img, 0, 0);
    this._grainDataUrl = `url("${c.toDataURL('image/png')}")`;
    this.releaseCanvas(c);
    document.documentElement.style.setProperty('--cached-grain-url', this._grainDataUrl);
    return this._grainDataUrl;
  },

  getState(key, fallback) {
    if (this._memState.has(key)) return this._memState.get(key);
    try {
      const raw = window.sessionStorage && window.sessionStorage.getItem(`np_sky_${key}`);
      if (raw !== null && raw !== undefined) {
        const parsed = JSON.parse(raw);
        this._memState.set(key, parsed);
        return parsed;
      }
    } catch (_err) {
      // WebView 沙箱禁用 domStorage 时自动降级至纯内存缓存
    }
    return fallback;
  },

  setState(key, value) {
    this._memState.set(key, value);
    try {
      if (window.sessionStorage) {
        window.sessionStorage.setItem(`np_sky_${key}`, JSON.stringify(value));
      }
    } catch (_err) {
      // Ignore storage sandbox restriction
    }
  }
};

/* =========================================================================
   模块 0：StellarCatalogLib (天文视星等 + 光谱色库 + 标准星图/插件注册库)
   外部插件可直接调用 window.StellarLib.registerChart(manifest) 导入约定格式星图，
   或调用 window.StellarLib.createDomStarNode(star) 用配套 CSS 渲染星星。
   ========================================================================= */
class StellarCatalogLib {
  constructor() {
    this.charts = new Map();
    this.spectralTokens = {};
    // 视星等分级表 (Apparent Magnitude: 数值越小越亮，严格保持原版星体与十字/对角星芒比例)
    this.magnitudeScale = {
      0: { radius: 4.4, haloMult: 7.2, rayMult: 3.8, diagRays: true, showLabel: true, labelFont: '600 12px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif' },
      1: { radius: 3.7, haloMult: 6.4, rayMult: 3.4, diagRays: true, showLabel: true, labelFont: '600 11.5px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif' },
      2: { radius: 3.0, haloMult: 5.2, rayMult: 2.6, diagRays: false, showLabel: true, labelFont: '500 10.5px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif' },
      3: { radius: 2.4, haloMult: 4.2, rayMult: 1.9, diagRays: false, showLabel: true, labelFont: '500 9.5px -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif' },
      4: { radius: 1.8, haloMult: 3.2, rayMult: 0, diagRays: false, showLabel: false, labelFont: '400 8.5px -apple-system, sans-serif' },
      5: { radius: 1.25, haloMult: 2.4, rayMult: 0, diagRays: false, showLabel: false, labelFont: '400 8px -apple-system, sans-serif' },
      6: { radius: 0.85, haloMult: 1.8, rayMult: 0, diagRays: false, showLabel: false, labelFont: '400 8px -apple-system, sans-serif' }
    };
    this.refreshSpectralTokensFromCSS();
  }

  refreshSpectralTokensFromCSS() {
    const styles = getComputedStyle(document.documentElement);
    const readVar = (name, fallback) => (styles.getPropertyValue(name) || '').trim() || fallback;

    const specs = [
      { key: 'champagne', fbMidH: 38, fbMidS: 84, fbMidL: 66, fbOutH: 34, fbCore: 'hsla(44, 96%, 96%, 0.99)', fbInner: 'hsla(40, 88%, 84%, 0.88)', fbLabel: 'hsla(42, 80%, 92%, 0.94)' },
      { key: 'aurora', fbMidH: 190, fbMidS: 88, fbMidL: 66, fbOutH: 198, fbCore: 'hsla(188, 100%, 97%, 0.99)', fbInner: 'hsla(188, 92%, 85%, 0.88)', fbLabel: 'hsla(190, 84%, 92%, 0.94)' },
      { key: 'rigel', fbMidH: 216, fbMidS: 86, fbMidL: 70, fbOutH: 224, fbCore: 'hsla(212, 100%, 98%, 0.98)', fbInner: 'hsla(214, 92%, 86%, 0.84)', fbLabel: 'hsla(214, 72%, 92%, 0.90)' },
      { key: 'amber', fbMidH: 24, fbMidS: 88, fbMidL: 62, fbOutH: 18, fbCore: 'hsla(30, 100%, 95%, 0.98)', fbInner: 'hsla(28, 92%, 78%, 0.86)', fbLabel: 'hsla(30, 84%, 88%, 0.92)' },
      { key: 'rose', fbMidH: 338, fbMidS: 76, fbMidL: 64, fbOutH: 326, fbCore: 'hsla(344, 100%, 96%, 0.98)', fbInner: 'hsla(342, 86%, 82%, 0.84)', fbLabel: 'hsla(340, 76%, 90%, 0.90)' },
      { key: 'frost', fbMidH: 212, fbMidS: 36, fbMidL: 82, fbOutH: 218, fbCore: 'hsla(210, 40%, 98%, 0.96)', fbInner: 'hsla(210, 35%, 92%, 0.78)', fbLabel: 'hsla(212, 34%, 90%, 0.84)' }
    ];

    specs.forEach((s) => {
      const midH = parseFloat(readVar(`--star-spec-${s.key}-mid-h`, String(s.fbMidH))) || s.fbMidH;
      const midS = parseFloat(readVar(`--star-spec-${s.key}-mid-s`, `${s.fbMidS}%`)) || s.fbMidS;
      const midL = parseFloat(readVar(`--star-spec-${s.key}-mid-l`, `${s.fbMidL}%`)) || s.fbMidL;
      const outH = parseFloat(readVar(`--star-spec-${s.key}-outer-h`, String(s.fbOutH))) || s.fbOutH;
      this.spectralTokens[s.key] = {
        key: s.key,
        core: readVar(`--star-spec-${s.key}-core`, s.fbCore),
        inner: readVar(`--star-spec-${s.key}-inner`, s.fbInner),
        midHue: midH,
        midSat: midS,
        midLight: midL,
        outerHue: outH,
        labelColor: readVar(`--star-spec-${s.key}-label`, s.fbLabel),
        rayPrefix: `hsla(${midH}, ${Math.min(100, midS + 6)}%, 94%, `
      };
    });
  }

  getSpectral(key) {
    const aliasMap = { milestone: 'champagne', index: 'aurora', standard: 'rigel', breathing: 'frost' };
    const resolved = aliasMap[key] || key || 'frost';
    return this.spectralTokens[resolved] || this.spectralTokens.frost;
  }

  getMagnitudeProfile(mag = 2) {
    const num = Number(mag);
    const safeMag = Number.isFinite(num) ? num : 2;
    const clamped = Math.max(0, Math.min(6, Math.round(safeMag)));
    return this.magnitudeScale[clamped] || this.magnitudeScale[2];
  }

  registerChart(manifest) {
    const normalized = {
      scrollAxis: 'vertical',
      extent: { widthFactor: 1.0, heightFactor: 1.92 },
      showPlanet: true,
      theme: { riftStrength: 0.88, seed: 20250520 },
      stellarGroups: [],
      nebulae: [],
      minorConstellations: [],
      stars: [],
      edges: [],
      ...manifest
    };
    normalized.stars = normalized.stars.map((st) => ({
      mag: 2,
      spectral: 'rigel',
      hoverLevel: 0,
      unlocked: true,
      labelOffset: { x: 15, y: -6 },
      ...st
    }));
    this.charts.set(normalized.id, normalized);
    return normalized;
  }

  getChart(chartId) {
    return this.charts.get(chartId);
  }

  listCharts() {
    return Array.from(this.charts.values());
  }

  createDomStarNode({ mag = 2, spectral = 'champagne', state = 'unlocked', title = '' } = {}) {
    const el = document.createElement('span');
    el.className = 'stellar-node';
    el.dataset.mag = String(Math.max(0, Math.min(6, Math.round(mag))));
    el.dataset.spectral = spectral;
    el.dataset.state = state;
    if (title) el.title = title;
    return el;
  }
}

/* =========================================================================
   主星图注册：按天文「星系群」聚拢星云色彩与恒星密度 + 右上角天龙微星群平衡留白
   ========================================================================= */
function registerBuiltInCharts(lib) {
  lib.registerChart({
    id: 'cygnus-main',
    name: '天鹅座深空',
    code: 'CYGNUS // DEEP SKY',
    scrollAxis: 'vertical',
    extent: { widthFactor: 1.0, heightFactor: 1.92 },
    showPlanet: true,
    theme: {
      seed: 20250520,
      riftStrength: 0.88
    },
    stellarGroups: [
      /* 星群 1：天鹅座北十字与北美洲星云核心群（绿圈区域：Deneb 香槟暖白 + NGC 7000 玫瑰红 + Sadr 冰青 + 暗裂谷 + Albireo 琥珀金） */
      {
        id: 'cygnus-northern-cross',
        cx: 0.32,
        cy: 0.175,
        rxSpread: 0.165,
        rySpread: 0.068,
        angle: 0.52,
        starCount: 600,
        tintWeights: { champagne: 0.20, cyan: 0.36, rose: 0.14, cool: 0.30 },
        riftSpine: [
          { rx: 0.295, ry: 0.125, r: 24 },
          { rx: 0.335, ry: 0.155, r: 28 },
          { rx: 0.378, ry: 0.188, r: 30 },
          { rx: 0.415, ry: 0.222, r: 28 },
          { rx: 0.440, ry: 0.252, r: 24 }
        ],
        nebulae: [
          { rx: 0.185, ry: 0.128, rad: 62, hue: 342, sat: 64, light: 48, alpha: 0.30 },
          { rx: 0.228, ry: 0.138, rad: 48, hue: 332, sat: 58, light: 54, alpha: 0.24 },
          { rx: 0.265, ry: 0.118, rad: 44, hue: 38, sat: 56, light: 50, alpha: 0.16 },
          { rx: 0.432, ry: 0.178, rad: 64, hue: 204, sat: 76, light: 56, alpha: 0.26 },
          { rx: 0.465, ry: 0.170, rad: 42, hue: 338, sat: 50, light: 50, alpha: 0.17 },
          { rx: 0.295, ry: 0.212, rad: 62, hue: 212, sat: 68, light: 55, alpha: 0.21 },
          { rx: 0.455, ry: 0.252, rad: 46, hue: 34, sat: 56, light: 48, alpha: 0.18 }
        ]
      },

      /* 星群 2（新增右上角平衡微星群）：天龙座头部 / 蝎虎微星群（填补右上角过空区域，克制不喧宾夺主） */
      {
        id: 'draco-head-knot',
        cx: 0.745,
        cy: 0.128,
        rxSpread: 0.088,
        rySpread: 0.030,
        angle: -0.22,
        starCount: 95,
        tintWeights: { champagne: 0.22, cyan: 0.38, rose: 0.04, cool: 0.36 },
        nebulae: [
          { rx: 0.745, ry: 0.128, rad: 38, hue: 210, sat: 64, light: 48, alpha: 0.13 }
        ]
      },

      /* 星群 3：天琴座织女星群 */
      {
        id: 'lyra-ring-group',
        cx: 0.675,
        cy: 0.202,
        rxSpread: 0.082,
        rySpread: 0.036,
        angle: -0.28,
        starCount: 165,
        tintWeights: { champagne: 0.10, cyan: 0.56, rose: 0.04, cool: 0.30 },
        nebulae: [
          { rx: 0.675, ry: 0.198, rad: 46, hue: 192, sat: 80, light: 56, alpha: 0.22 },
          { rx: 0.635, ry: 0.215, rad: 36, hue: 222, sat: 64, light: 50, alpha: 0.15 }
        ]
      },

      /* 星群 4：天鹰座河鼓星群 */
      {
        id: 'aquila-rift-group',
        cx: 0.235,
        cy: 0.338,
        rxSpread: 0.125,
        rySpread: 0.055,
        angle: -0.46,
        starCount: 350,
        tintWeights: { champagne: 0.34, cyan: 0.26, rose: 0.08, cool: 0.32 },
        riftSpine: [
          { rx: 0.285, ry: 0.315, r: 24 },
          { rx: 0.235, ry: 0.352, r: 26 }
        ],
        nebulae: [
          { rx: 0.265, ry: 0.302, rad: 56, hue: 38, sat: 58, light: 50, alpha: 0.21 },
          { rx: 0.192, ry: 0.368, rad: 52, hue: 28, sat: 62, light: 48, alpha: 0.20 },
          { rx: 0.245, ry: 0.345, rad: 58, hue: 204, sat: 68, light: 52, alpha: 0.17 }
        ]
      },

      /* 星群 5：蛇夫座与武仙星流 */
      {
        id: 'ophiuchus-hercules-group',
        cx: 0.575,
        cy: 0.458,
        rxSpread: 0.135,
        rySpread: 0.056,
        angle: 0.34,
        starCount: 330,
        tintWeights: { champagne: 0.14, cyan: 0.44, rose: 0.10, cool: 0.32 },
        nebulae: [
          { rx: 0.565, ry: 0.448, rad: 60, hue: 190, sat: 76, light: 54, alpha: 0.22 },
          { rx: 0.625, ry: 0.478, rad: 52, hue: 254, sat: 54, light: 48, alpha: 0.19 }
        ]
      },

      /* 星群 6：仙王座象鼻星云与石榴星群 */
      {
        id: 'cepheus-garnet-group',
        cx: 0.345,
        cy: 0.575,
        rxSpread: 0.145,
        rySpread: 0.062,
        angle: -0.35,
        starCount: 380,
        tintWeights: { champagne: 0.18, cyan: 0.28, rose: 0.24, cool: 0.30 },
        riftSpine: [
          { rx: 0.325, ry: 0.565, r: 26 },
          { rx: 0.375, ry: 0.598, r: 24 }
        ],
        nebulae: [
          { rx: 0.352, ry: 0.545, rad: 60, hue: 214, sat: 70, light: 54, alpha: 0.22 },
          { rx: 0.285, ry: 0.595, rad: 56, hue: 344, sat: 62, light: 48, alpha: 0.25 },
          { rx: 0.395, ry: 0.605, rad: 48, hue: 36, sat: 54, light: 48, alpha: 0.16 }
        ]
      },

      /* 星群 7：仙后座深空 W 星群 */
      {
        id: 'cassiopeia-w-group',
        cx: 0.535,
        cy: 0.775,
        rxSpread: 0.165,
        rySpread: 0.068,
        angle: 0.28,
        starCount: 410,
        tintWeights: { champagne: 0.26, cyan: 0.34, rose: 0.14, cool: 0.26 },
        nebulae: [
          { rx: 0.515, ry: 0.748, rad: 62, hue: 34, sat: 62, light: 50, alpha: 0.22 },
          { rx: 0.585, ry: 0.785, rad: 58, hue: 194, sat: 76, light: 54, alpha: 0.22 },
          { rx: 0.635, ry: 0.812, rad: 48, hue: 336, sat: 56, light: 50, alpha: 0.18 }
        ]
      }
    ],

    stars: [
      { id: 'deneb', name: 'Deneb', ra: 'RA 20h 41m', dec: 'Dec +45° 17′', rx: 0.29, ry: 0.11, mag: 1, spectral: 'champagne', labelOffset: { x: 16, y: -8 } },
      { id: 'ngc7000-core', name: 'NGC 7000', ra: 'RA 20h 58m', dec: 'Dec +44° 20′', rx: 0.16, ry: 0.145, mag: 3, spectral: 'rose', labelOffset: { x: 12, y: 8 } },
      { id: 'sadr', name: 'Sadr', ra: 'RA 20h 22m', dec: 'Dec +40° 15′', rx: 0.43, ry: 0.175, mag: 2, spectral: 'rigel', labelOffset: { x: 14, y: -6 } },
      { id: 'vega', name: 'Vega', ra: 'RA 18h 36m', dec: 'Dec +38° 47′', rx: 0.68, ry: 0.195, mag: 0, spectral: 'aurora', labelOffset: { x: 16, y: -4 } },
      { id: 'albireo', name: 'Albireo', ra: 'RA 19h 30m', dec: 'Dec +27° 57′', rx: 0.46, ry: 0.255, mag: 2, spectral: 'amber', labelOffset: { x: 14, y: 4 } },
      { id: 'altair', name: 'Altair', ra: 'RA 19h 50m', dec: 'Dec +08° 52′', rx: 0.27, ry: 0.295, mag: 1, spectral: 'champagne', labelOffset: { x: 16, y: 3 } },
      { id: 'tarazed', name: 'Tarazed', ra: 'RA 19h 46m', dec: 'Dec +10° 36′', rx: 0.18, ry: 0.375, mag: 3, spectral: 'amber', labelOffset: { x: 14, y: -4 } },
      { id: 'rasalhague', name: 'Rasalhague', ra: 'RA 17h 34m', dec: 'Dec +12° 33′', rx: 0.56, ry: 0.445, mag: 1, spectral: 'aurora', labelOffset: { x: 15, y: -5 } },
      { id: 'alderamin', name: 'Alderamin', ra: 'RA 21h 18m', dec: 'Dec +62° 35′', rx: 0.35, ry: 0.535, mag: 2, spectral: 'rigel', labelOffset: { x: 15, y: -4 } },
      { id: 'erakis', name: 'Mu Cephei', ra: 'RA 21h 43m', dec: 'Dec +58° 46′', rx: 0.27, ry: 0.602, mag: 3, spectral: 'rose', labelOffset: { x: 13, y: 4 } },
      { id: 'caph', name: 'Caph', ra: 'RA 00h 09m', dec: 'Dec +59° 09′', rx: 0.42, ry: 0.725, mag: 2, spectral: 'champagne', labelOffset: { x: 14, y: -5 } },
      { id: 'schedar', name: 'Schedar', ra: 'RA 00h 40m', dec: 'Dec +56° 32′', rx: 0.51, ry: 0.758, mag: 1, spectral: 'amber', labelOffset: { x: 15, y: -6 } },
      { id: 'navi', name: 'Gamma Cas', ra: 'RA 00h 56m', dec: 'Dec +60° 43′', rx: 0.59, ry: 0.785, mag: 2, spectral: 'aurora', labelOffset: { x: 14, y: -4 } }
    ],

    edges: [
      ['deneb', 'vega'],
      ['vega', 'altair'],
      ['altair', 'deneb'],
      ['deneb', 'sadr'],
      ['sadr', 'albireo'],
      ['albireo', 'vega'],
      ['altair', 'tarazed'],
      ['albireo', 'rasalhague'],
      ['rasalhague', 'alderamin'],
      ['alderamin', 'tarazed'],
      ['alderamin', 'erakis'],
      ['alderamin', 'caph'],
      ['caph', 'schedar'],
      ['schedar', 'navi']
    ],

    minorConstellations: [
      // 右上角天龙座头部小菱形（填补右上角过空视觉，为后续预留区提供优雅深空背景衬托）
      {
        lines: [[0, 1], [1, 2], [2, 3], [3, 0]],
        points: [
          { rx: 0.70, ry: 0.118, r: 1.4 },
          { rx: 0.76, ry: 0.112, r: 1.6, bright: true },
          { rx: 0.79, ry: 0.138, r: 1.4 },
          { rx: 0.72, ry: 0.144, r: 1.5 }
        ]
      },
      // 天琴座渐台增星平行四边形
      {
        lines: [[0, 1], [1, 2], [2, 3], [3, 0]],
        points: [
          { rx: 0.64, ry: 0.215, r: 1.4 },
          { rx: 0.69, ry: 0.228, r: 1.5, bright: true },
          { rx: 0.67, ry: 0.248, r: 1.4 },
          { rx: 0.62, ry: 0.235, r: 1.3 }
        ]
      },
      // 海豚座菱形小星群
      {
        lines: [[0, 1], [1, 2], [2, 3], [3, 0], [2, 4]],
        points: [
          { rx: 0.39, ry: 0.355, r: 1.5, bright: true },
          { rx: 0.43, ry: 0.368, r: 1.4 },
          { rx: 0.41, ry: 0.388, r: 1.4 },
          { rx: 0.37, ry: 0.374, r: 1.3 },
          { rx: 0.38, ry: 0.415, r: 1.3 }
        ]
      },
      // 仙后座东翼连线
      {
        lines: [[0, 1], [1, 2]],
        points: [
          { rx: 0.59, ry: 0.785, r: 1.4 },
          { rx: 0.66, ry: 0.818, r: 1.6, bright: true },
          { rx: 0.73, ry: 0.792, r: 1.4 }
        ]
      }
    ]
  });
}

/* =========================================================================
   模块 1：TicketGeometryRenderer (主票外框与左侧副票倾斜齿孔几何渲染器)
   ========================================================================= */
class TicketGeometryRenderer {
  constructor(ticketShell, outerBorderSvg, stubDrawer, stubPerforationSvg) {
    this.ticketShell = ticketShell;
    this.outerBorderSvg = outerBorderSvg;
    this.stubDrawer = stubDrawer;
    this.stubPerforationSvg = stubPerforationSvg;

    this.cachedShellLeft = 0;
    this.cachedShellTop = 0;
    this.cachedShellW = 0;
    this.cachedShellH = 0;
    this.cachedStubW = 0;
    this.cachedStubH = 0;
  }

  update(force = false) {
    const shellRect = this.ticketShell.getBoundingClientRect();
    this.cachedShellLeft = shellRect.left;
    this.cachedShellTop = shellRect.top;
    const W = Math.round(shellRect.width);
    const H = Math.round(shellRect.height);

    if (W > 0 && H > 0 && (force || W !== this.cachedShellW || H !== this.cachedShellH)) {
      this.cachedShellW = W;
      this.cachedShellH = H;
      const R = 20;
      this.outerBorderSvg.setAttribute('viewBox', `0 0 ${W} ${H}`);
      this.outerBorderSvg.innerHTML = `
        <defs>
          <linearGradient id="shellEdgeGrad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stop-color="hsla(196, 75%, 78%, 0.52)" />
            <stop offset="35%" stop-color="hsla(218, 38%, 36%, 0.28)" />
            <stop offset="70%" stop-color="hsla(222, 38%, 32%, 0.26)" />
            <stop offset="100%" stop-color="hsla(198, 72%, 74%, 0.48)" />
          </linearGradient>
        </defs>
        <rect x="0.75" y="0.75" width="${W - 1.5}" height="${H - 1.5}" rx="${R}"
              fill="none" stroke="url(#shellEdgeGrad)" stroke-width="1.5"
              vector-effect="non-scaling-stroke" />
      `;
    }

    const stubW = this.stubDrawer.offsetWidth || 260;
    const stubH = this.stubDrawer.offsetHeight || H;
    if (stubW <= 0 || stubH <= 0) return;
    if (!force && stubW === this.cachedStubW && stubH === this.cachedStubH) return;

    this.cachedStubW = stubW;
    this.cachedStubH = stubH;

    const perfX = stubW - 8;
    const notchRx = 12;
    const notchRy = 11;
    const holeRx = 3.2;
    const holeRy = 5.8;
    const marginY = 30;
    const availH = Math.max(100, stubH - marginY * 2);
    const holeCount = Math.max(12, Math.round(availH / 23) + 1);
    const stepY = availH / (holeCount - 1);

    let holesMaskMarkup = '';
    let holesRimMarkup = '';
    for (let i = 0; i < holeCount; i++) {
      const cy = (marginY + i * stepY).toFixed(2);
      holesMaskMarkup += `<ellipse cx="${perfX}" cy="${cy}" rx="${holeRx}" ry="${holeRy}" fill="black" />`;
      holesRimMarkup += `
        <ellipse cx="${perfX - 0.5}" cy="${cy - 0.5}" rx="${holeRx + 0.6}" ry="${holeRy + 0.6}"
                 fill="none" stroke="hsla(232, 85%, 2%, 0.92)" stroke-width="1.1" />
        <ellipse cx="${perfX}" cy="${cy}" rx="${holeRx + 0.2}" ry="${holeRy + 0.2}"
                 fill="none" stroke="hsla(212, 48%, 68%, 0.38)" stroke-width="0.95" />
      `;
    }

    const maskSvg = `
      <svg xmlns="http://www.w3.org/2000/svg" width="${stubW}" height="${stubH}" viewBox="0 0 ${stubW} ${stubH}">
        <defs>
          <mask id="stubPerfMask">
            <rect width="${perfX}" height="${stubH}" rx="16" fill="white" />
            <ellipse cx="${perfX}" cy="8" rx="${notchRx}" ry="${notchRy}" fill="black" />
            <ellipse cx="${perfX}" cy="${stubH - 8}" rx="${notchRx}" ry="${notchRy}" fill="black" />
            ${holesMaskMarkup}
          </mask>
        </defs>
        <rect width="${stubW}" height="${stubH}" fill="white" mask="url(#stubPerfMask)" />
      </svg>
    `.trim();

    const encodedMask = 'url("data:image/svg+xml;utf8,' + encodeURIComponent(maskSvg) + '")';
    this.stubDrawer.style.webkitMaskImage = encodedMask;
    this.stubDrawer.style.maskImage = encodedMask;
    this.stubDrawer.style.webkitMaskSize = `${stubW}px ${stubH}px`;
    this.stubDrawer.style.maskSize = `${stubW}px ${stubH}px`;

    this.stubPerforationSvg.setAttribute('viewBox', `0 0 ${stubW} ${stubH}`);
    this.stubPerforationSvg.innerHTML = `
      <defs>
        <linearGradient id="stubCreaseGrad" x1="0%" y1="0%" x2="0%" y2="100%">
          <stop offset="0%" stop-color="hsla(210, 52%, 70%, 0.38)" />
          <stop offset="50%" stop-color="hsla(216, 38%, 52%, 0.18)" />
          <stop offset="100%" stop-color="hsla(210, 52%, 70%, 0.38)" />
        </linearGradient>
      </defs>
      <line x1="${perfX}" y1="${notchRy + 8}" x2="${perfX}" y2="${stubH - notchRy - 8}"
            stroke="url(#stubCreaseGrad)" stroke-width="1.3" stroke-dasharray="3 4" />
      <ellipse cx="${perfX}" cy="8" rx="${notchRx}" ry="${notchRy}"
               fill="none" stroke="hsla(210, 48%, 68%, 0.42)" stroke-width="1.1" />
      <ellipse cx="${perfX}" cy="${stubH - 8}" rx="${notchRx}" ry="${notchRy}"
               fill="none" stroke="hsla(210, 48%, 68%, 0.42)" stroke-width="1.1" />
      ${holesRimMarkup}
    `;
  }
}

/* =========================================================================
   模块 2：StubDrawerController (左侧倾斜齿孔副票抽屉控制器)
   ========================================================================= */
class StubDrawerController {
  constructor({ stubDrawer, stubBackdrop, leftEdgeSwipeZone, geometryRenderer, onNavigate, onOpenSubTicket, onEdgePullOpened, onStateChange }) {
    this.stubDrawer = stubDrawer;
    this.stubBackdrop = stubBackdrop;
    this.leftEdgeSwipeZone = leftEdgeSwipeZone;
    this.geometry = geometryRenderer;
    this.onNavigate = onNavigate;
    this.onOpenSubTicket = onOpenSubTicket;
    this.onEdgePullOpened = onEdgePullOpened;
    this.onStateChange = onStateChange;

    this.isOpen = false;
    this.isSwiping = false;
    this.swipeStartX = 0;
    this.currentProgress = 0;
    this.velocityX = 0;
    this.lastX = 0;

    this.isClosingSwipe = false;
    this.closeStartX = 0;
    this.closeStartY = 0;

    this.bindEvents();
    this.bindNavigationItems();
  }

  setOpen(open) {
    this.isOpen = Boolean(open);
    this.currentProgress = this.isOpen ? 1 : 0;
    this.stubDrawer.classList.remove('dragging');
    this.stubDrawer.style.transform = '';
    this.stubBackdrop.style.opacity = '';
    this.stubDrawer.classList.toggle('open', this.isOpen);
    this.stubBackdrop.classList.toggle('open', this.isOpen);
    if (this.onStateChange) this.onStateChange();
  }

  applyDragProgress(progress) {
    this.stubDrawer.classList.add('dragging');
    this.currentProgress = Math.max(0, Math.min(1.06, progress));
    const tx = -112 + this.currentProgress * 112;
    const rot = -1.5 + this.currentProgress * 3.85;
    this.stubDrawer.style.transform = `translate3d(${tx.toFixed(2)}%, 0, 0) rotate(${rot.toFixed(2)}deg)`;
    this.stubBackdrop.style.opacity = Math.min(1, this.currentProgress).toFixed(3);
  }

  cancelExternalPreview() {
    if (!this.isOpen) {
      this.stubDrawer.classList.remove('dragging');
      this.stubDrawer.style.transform = '';
      this.stubBackdrop.style.opacity = '';
      this.currentProgress = 0;
    }
  }

  bindEvents() {
    this.leftEdgeSwipeZone.addEventListener('pointerdown', (e) => {
      e.stopPropagation();
      this.isSwiping = true;
      this.swipeStartX = e.clientX;
      this.lastX = e.clientX;
      this.velocityX = 0;
      this.stubDrawer.classList.add('dragging');
      this.leftEdgeSwipeZone.setPointerCapture(e.pointerId);
    });

    this.leftEdgeSwipeZone.addEventListener('pointermove', (e) => {
      if (!this.isSwiping) return;
      const stubW = this.geometry.cachedStubW || 256;
      const deltaX = e.clientX - this.swipeStartX;
      this.velocityX = e.clientX - this.lastX;
      this.lastX = e.clientX;
      const baseProgress = this.isOpen ? 1 : 0;
      this.applyDragProgress(baseProgress + deltaX / stubW);
    });

    const finishEdgeSwipe = (e) => {
      if (!this.isSwiping) return;
      this.isSwiping = false;
      if (e && this.leftEdgeSwipeZone.hasPointerCapture(e.pointerId)) {
        this.leftEdgeSwipeZone.releasePointerCapture(e.pointerId);
      }
      const shouldOpen = this.currentProgress > 0.28 || this.velocityX > 4.5;
      this.setOpen(shouldOpen);
      if (shouldOpen && this.onEdgePullOpened) {
        this.onEdgePullOpened();
      }
    };

    this.leftEdgeSwipeZone.addEventListener('pointerup', finishEdgeSwipe);
    this.leftEdgeSwipeZone.addEventListener('pointercancel', finishEdgeSwipe);

    this.stubDrawer.addEventListener('pointerdown', (e) => {
      if (!this.isOpen) return;
      this.closeStartX = e.clientX;
      this.closeStartY = e.clientY;
      this.lastX = e.clientX;
      this.velocityX = 0;
      this.isClosingSwipe = false;
    });

    this.stubDrawer.addEventListener('pointermove', (e) => {
      if (!this.isOpen || this.closeStartX === 0) return;
      const dx = e.clientX - this.closeStartX;
      const dy = e.clientY - this.closeStartY;

      if (!this.isClosingSwipe && dx < -10 && Math.abs(dx) > Math.abs(dy) * 1.2) {
        this.isClosingSwipe = true;
        this.stubDrawer.classList.add('dragging');
        this.stubDrawer.setPointerCapture(e.pointerId);
      }

      if (this.isClosingSwipe) {
        const stubW = this.geometry.cachedStubW || 256;
        this.velocityX = e.clientX - this.lastX;
        this.lastX = e.clientX;
        this.applyDragProgress(1 + dx / stubW);
      }
    });

    const finishCloseSwipe = (e) => {
      if (this.closeStartX === 0) return;
      this.closeStartX = 0;
      if (!this.isClosingSwipe) return;
      this.isClosingSwipe = false;
      if (e && this.stubDrawer.hasPointerCapture(e.pointerId)) {
        this.stubDrawer.releasePointerCapture(e.pointerId);
      }
      const shouldKeepOpen = this.currentProgress > 0.65 && this.velocityX > -4.5;
      this.setOpen(shouldKeepOpen);
    };

    this.stubDrawer.addEventListener('pointerup', finishCloseSwipe);
    this.stubDrawer.addEventListener('pointercancel', finishCloseSwipe);
    this.stubBackdrop.addEventListener('click', () => this.setOpen(false));
  }

  bindNavigationItems() {
    this.pluginNavSlot = document.getElementById('stubPluginNavSlot');
    const activeHeaderIcon = document.getElementById('activeHeaderIcon');
    const activeHeaderTitle = document.getElementById('activeHeaderTitle');
    const activeHeaderCode = document.getElementById('activeHeaderCode');

    // 事件委托：同时支持内置「系统设置」及后续插件动态注册至 #stubPluginNavSlot 的任意一/二级菜单项
    this.stubDrawer.addEventListener('click', (e) => {
      const subSlot = e.target.closest('.stub-sub-slot');
      if (subSlot) {
        const allSubSlots = this.stubDrawer.querySelectorAll('.stub-sub-slot');
        const allPrimary = this.stubDrawer.querySelectorAll('.stub-primary-item');
        allSubSlots.forEach((el) => el.classList.toggle('active', el === subSlot));

        const parentBlock = subSlot.closest('.stub-nav-block');
        const primaryBtn = parentBlock ? parentBlock.querySelector('.stub-primary-item') : null;
        const secPrefix = primaryBtn && primaryBtn.dataset.code
          ? primaryBtn.dataset.code.split('//')[0].trim()
          : 'PLUGIN';

        allPrimary.forEach((item) => item.classList.toggle('active', item === primaryBtn));

        // 若二级子项绑定了自定义路由回调（如分流跳转至「主票毛玻璃/星图」或「展开联票功能页」），优先执行回调
        if (typeof subSlot._onSelect === 'function') {
          subSlot._onSelect(subSlot);
          return;
        }

        if (primaryBtn && primaryBtn.dataset.title && activeHeaderTitle) {
          activeHeaderTitle.textContent = primaryBtn.dataset.title;
        }
        if (subSlot.dataset.meta && activeHeaderCode) {
          activeHeaderCode.textContent = `${secPrefix} // ${subSlot.dataset.meta}`;
        }
        if (subSlot.dataset.icon && activeHeaderIcon) {
          activeHeaderIcon.innerHTML = `<svg><use href="${subSlot.dataset.icon}"></use></svg>`;
        }
        const chartId = subSlot.dataset.chart || 'cygnus-main';
        const scrollX = subSlot.dataset.scrollX !== undefined ? parseFloat(subSlot.dataset.scrollX) : null;
        const scrollY = subSlot.dataset.scrollY !== undefined ? parseFloat(subSlot.dataset.scrollY) : null;
        if (this.onNavigate) {
          this.onNavigate({ chartId, scrollX, scrollY });
        }
        return;
      }

      const btn = e.target.closest('.stub-primary-item');
      if (!btn) return;

      const allPrimary = this.stubDrawer.querySelectorAll('.stub-primary-item');
      const allBlocks = this.stubDrawer.querySelectorAll('.stub-nav-block');

      if (btn.dataset.subticketId) {
        allPrimary.forEach((item) => item.classList.toggle('active', item === btn));
        this.setOpen(false);
        if (this.onOpenSubTicket) {
          this.onOpenSubTicket({
            id: btn.dataset.subticketId,
            title: btn.dataset.subticketTitle || btn.textContent.trim(),
            code: btn.dataset.subticketCode || 'SYS // MODULE',
            subtitle: btn.dataset.subticketSubtitle || 'EXPANDED SUB-TICKET TEMPLATE',
            serial: btn.dataset.subticketSerial || 'SHEET NO.\nNP-2025-EXT'
          });
        }
        return;
      }

      const navId = btn.dataset.navId;
      // 含二级子选项的插件一级项：点击仅在侧边副券内原位展开/收起子菜单，不直接跳走
      if (btn.dataset.hasSubitems === 'true') {
        allPrimary.forEach((item) => item.classList.toggle('active', item === btn));
        allBlocks.forEach((blk) => {
          if (blk.dataset.block === navId) {
            blk.classList.toggle('expanded');
          } else {
            blk.classList.remove('expanded');
          }
        });
        return;
      }

      if (typeof btn._onSelect === 'function') {
        allPrimary.forEach((item) => item.classList.toggle('active', item === btn));
        btn._onSelect(btn);
        return;
      }

      const title = btn.dataset.title;
      const code = btn.dataset.code;
      const iconHref = btn.dataset.icon || '#icon-starburst';
      const chartId = btn.dataset.chart || 'cygnus-main';
      const scrollX = btn.dataset.scrollX !== undefined ? parseFloat(btn.dataset.scrollX) : null;
      const scrollY = btn.dataset.scrollY !== undefined ? parseFloat(btn.dataset.scrollY) : null;

      allPrimary.forEach((item) => item.classList.toggle('active', item === btn));
      allBlocks.forEach((blk) => {
        if (blk.dataset.block === navId) {
          blk.classList.toggle('expanded');
        } else {
          blk.classList.remove('expanded');
        }
      });

      if (title && activeHeaderTitle) activeHeaderTitle.textContent = title;
      if (code && activeHeaderCode) activeHeaderCode.textContent = code;
      if (activeHeaderIcon) {
        activeHeaderIcon.innerHTML = `<svg><use href="${iconHref}"></use></svg>`;
      }
      if (this.onNavigate) {
        this.onNavigate({ chartId, scrollX, scrollY });
      }
    });
  }

  /**
   * 供外部插件动态注册副票一级章节与二级子菜单（默认腾空预留）
   */
  registerNavChapter(chapter = {}) {
    if (!this.pluginNavSlot) return null;
    const blockId = chapter.id || `plugin-sec-${Date.now()}`;
    const block = document.createElement('div');
    block.className = 'stub-nav-block';
    block.dataset.block = blockId;

    const btn = document.createElement('button');
    btn.type = 'button';
    btn.className = 'stub-primary-item';
    if (chapter.subticketId) {
      btn.dataset.subticketId = chapter.subticketId;
      btn.dataset.subticketTitle = chapter.title || '扩展模块';
      btn.dataset.subticketCode = chapter.code || 'EXT // MODULE';
      if (chapter.subtitle) btn.dataset.subticketSubtitle = chapter.subtitle;
      if (chapter.serial) btn.dataset.subticketSerial = chapter.serial;
    } else {
      btn.dataset.navId = blockId;
      btn.dataset.title = chapter.title || '插件章节';
      btn.dataset.code = chapter.code || 'EXT // PLUGIN';
      btn.dataset.icon = chapter.icon || '#icon-starburst';
      if (chapter.chartId) btn.dataset.chart = chapter.chartId;
      if (chapter.scrollX !== undefined) btn.dataset.scrollX = String(chapter.scrollX);
      if (chapter.scrollY !== undefined) btn.dataset.scrollY = String(chapter.scrollY);
    }

    const secTag = chapter.secLabel || 'EXT';
    const hasSubItems = Array.isArray(chapter.subItems) && chapter.subItems.length > 0;
    if (hasSubItems) {
      block.classList.add('stub-expandable-group');
      btn.dataset.hasSubitems = 'true';
      if (chapter.defaultExpanded) {
        block.classList.add('expanded');
      }
    }
    if (typeof chapter.onSelect === 'function') {
      btn._onSelect = chapter.onSelect;
    }
    const rightIndicator = (chapter.subticketId || (!hasSubItems && typeof chapter.onSelect === 'function'))
      ? '<span class="stub-jump-arrow">▸</span>'
      : (hasSubItems ? '<span class="stub-chapter-chevron">▾</span>' : '');

    btn.innerHTML = `
      <span class="stub-chapter-left">
        <span class="stub-chapter-diamond"></span>
        <span class="stub-chapter-title"></span>
      </span>
      <span class="stub-chapter-right">
        <span class="stub-chapter-sec"></span>
        ${rightIndicator}
      </span>
    `;
    btn.querySelector('.stub-chapter-title').textContent = chapter.title || '插件章节';
    btn.querySelector('.stub-chapter-sec').textContent = secTag;
    block.appendChild(btn);

    if (hasSubItems && !chapter.subticketId) {
      const listEl = document.createElement('div');
      listEl.className = 'stub-subitems-list';
      chapter.subItems.forEach((sub) => {
        const subBtn = document.createElement('button');
        subBtn.type = 'button';
        subBtn.className = 'stub-sub-slot';
        subBtn.dataset.meta = sub.meta || sub.coord || 'TARGET';
        subBtn.dataset.icon = sub.icon || '#icon-starburst';
        if (sub.chartId || chapter.chartId) subBtn.dataset.chart = sub.chartId || chapter.chartId;
        if (sub.scrollX !== undefined) subBtn.dataset.scrollX = String(sub.scrollX);
        if (sub.scrollY !== undefined) subBtn.dataset.scrollY = String(sub.scrollY);
        subBtn.innerHTML = `
          <span class="sub-slot-icon"><svg><use href="${subBtn.dataset.icon}"></use></svg></span>
          <span class="sub-slot-main">
            <span class="sub-slot-name"></span>
            <span class="sub-slot-sub"></span>
          </span>
          <span class="sub-slot-coord"></span>
        `;
        subBtn.querySelector('.sub-slot-name').textContent = sub.name || '子项';
        subBtn.querySelector('.sub-slot-sub').textContent = sub.subtitle || '';
        subBtn.querySelector('.sub-slot-coord').textContent = sub.coord || '';
        if (typeof sub.onSelect === 'function') {
          subBtn._onSelect = sub.onSelect;
        }
        listEl.appendChild(subBtn);
      });
      block.appendChild(listEl);
    }

    this.pluginNavSlot.appendChild(block);
    return block;
  }

  clearPluginNav() {
    if (this.pluginNavSlot) {
      this.pluginNavSlot.innerHTML = '';
    }
  }
}

/* =========================================================================
   模块 3：GlassSheetController (纯 GPU translate3d 零重排推拉 + 预烘焙模糊背景同步器)
   核心升级：
   - 容器高度全程恒定（MAX_RATIO），推拉与松手回弹 100% 通过 transform: translate3d(0, y, 0) 驱动，零 Flexbox 重排；
   - 预烘焙 1/5 分辨率深空高斯模糊纹理按脏标记（dirtyKey）同步贴图，彻底消除实时 CSS backdrop-filter 掉帧；
   - 彻底解除观察窗开启期间的手柄锁定，用户无需等待 8.5s CD 即可随时推拉毛玻璃高度。
   ========================================================================= */
class GlassSheetController {
  constructor({
    glassSheetWrapper,
    glassSheetSurface,
    glassFrostedBgCanvas,
    glassPullHandle,
    glassContentSlot,
    geometryRenderer,
    onRatioChange,
    onPullStateChange
  }) {
    this.wrapper = glassSheetWrapper;
    this.surface = glassSheetSurface || glassSheetWrapper.querySelector('.glass-sheet-surface');
    this.frostedCanvas = glassFrostedBgCanvas || document.getElementById('glassFrostedBgCanvas');
    this.frostedCtx = this.frostedCanvas ? this.frostedCanvas.getContext('2d', { alpha: false }) : null;
    this.pullHandle = glassPullHandle;
    this.contentSlot = glassContentSlot;
    this.geometry = geometryRenderer;
    this.onRatioChange = onRatioChange;
    this.onPullStateChange = onPullStateChange;

    const cachedRatio = PlanetariumCacheHub.getState('sheetRatio.v2', CONFIG.GLASS.RATIO_HALF);
    this.currentRatio = Math.max(CONFIG.GLASS.MIN_RATIO, Math.min(CONFIG.GLASS.MAX_RATIO, Number(cachedRatio) || CONFIG.GLASS.RATIO_HALF));
    this.visualRatio = this.currentRatio;
    this.isPulling = false;
    this.isSnapping = false;
    this.pullStartY = 0;
    this.pullStartRatio = this.currentRatio;

    this.maxTopPx = 110;
    this.maxSurfaceH = 580;
    this.surfaceWidth = 340;
    this.currentTranslateY = 0;
    this.lastAppliedTranslateY = NaN;
    this.frostedScale = 0.34;
    this.lastFrostedKey = '';

    this.bindEvents();
  }

  syncLayoutMetrics(force = false) {
    const shellW = this.geometry.cachedShellW || 380;
    const shellH = this.geometry.cachedShellH || 760;
    const maxTop = Math.round(shellH * (1 - CONFIG.GLASS.MAX_RATIO * 0.01));
    const maxSurfH = Math.max(220, Math.round(shellH * (CONFIG.GLASS.MAX_RATIO * 0.01) - 44));
    const surfW = Math.max(240, shellW - 28);
    const tier = PlanetariumCacheHub.getRenderTier();
    this.frostedScale = tier === 'fluent' ? 0.26 : (tier === 'extreme' ? 0.42 : 0.34);

    if (force || maxTop !== this.maxTopPx || maxSurfH !== this.maxSurfaceH || surfW !== this.surfaceWidth) {
      this.maxTopPx = maxTop;
      this.maxSurfaceH = maxSurfH;
      this.surfaceWidth = surfW;
      if (this.wrapper) {
        this.wrapper.style.setProperty('--glass-max-top', `${maxTop}px`);
        this.wrapper.style.setProperty('--glass-max-surface-h', `${maxSurfH}px`);
      }
      if (this.frostedCanvas && this.frostedCtx) {
        this.frostedCanvas.width = Math.max(48, Math.round(surfW * this.frostedScale));
        this.frostedCanvas.height = Math.max(64, Math.round(maxSurfH * this.frostedScale));
        this.frostedCtx.imageSmoothingEnabled = true;
        this.lastFrostedKey = '';
      }
      this.lastAppliedTranslateY = NaN;
      this.commitVisualTransform();
    }
  }

  commitVisualTransform() {
    const shellH = this.geometry.cachedShellH || 760;
    this.currentTranslateY = Math.max(0, (CONFIG.GLASS.MAX_RATIO - this.visualRatio) * 0.01 * shellH);
    if (this.surface && (Number.isNaN(this.lastAppliedTranslateY) || Math.abs(this.currentTranslateY - this.lastAppliedTranslateY) > 0.04)) {
      this.lastAppliedTranslateY = this.currentTranslateY;
      this.surface.style.transform = `translate3d(0, ${this.currentTranslateY.toFixed(2)}px, 0)`;
    }
  }

  applyRatio(ratio, options = {}) {
    const clamped = Math.max(CONFIG.GLASS.MIN_RATIO, Math.min(CONFIG.GLASS.MAX_RATIO, ratio));
    this.currentRatio = clamped;
    PlanetariumCacheHub.setState('sheetRatio.v2', Number(clamped.toFixed(2)));

    if (options.immediate || this.isPulling) {
      this.visualRatio = clamped;
      this.isSnapping = false;
      this.commitVisualTransform();
    } else {
      this.isSnapping = Math.abs(this.visualRatio - clamped) > 0.03;
      if (!this.isSnapping) {
        this.visualRatio = clamped;
        this.commitVisualTransform();
      }
    }

    if (this.onRatioChange) this.onRatioChange(this.currentRatio);
  }

  update(dt) {
    if (!this.isPulling && this.isSnapping) {
      const diff = this.currentRatio - this.visualRatio;
      if (Math.abs(diff) <= 0.03) {
        this.visualRatio = this.currentRatio;
        this.isSnapping = false;
      } else {
        const ease = 1 - Math.exp(-16.5 * Math.min(0.05, dt || 0.016));
        this.visualRatio += diff * ease;
      }
      this.commitVisualTransform();
    }
  }

  renderFrostedBackdrop(starfield) {
    if (!this.frostedCtx || !this.frostedCanvas || !starfield) return;
    if (this.frostedCanvas.width === 0 || this.frostedCanvas.height === 0) {
      this.syncLayoutMetrics(true);
    }
    const chartId = starfield.activeChartId;
    const sx = Math.round(starfield.currentScrollX * 2) * 0.5;
    const sy = Math.round(starfield.currentScrollY * 2) * 0.5;
    const ty = Math.round(this.currentTranslateY * 2) * 0.5;
    const key = `${chartId}|${sx}|${sy}|${ty}`;
    if (key === this.lastFrostedKey) return;
    this.lastFrostedKey = key;

    const frostedBmp = starfield.ensureFrostedSkyBitmap(chartId);
    if (!frostedBmp) return;

    const ctx = this.frostedCtx;
    const cw = this.frostedCanvas.width;
    const ch = this.frostedCanvas.height;
    const s = this.frostedScale;

    ctx.fillStyle = '#060a14';
    ctx.fillRect(0, 0, cw, ch);

    const surfaceLeftInSky = 4;
    const surfaceTopInSky = this.maxTopPx + this.currentTranslateY;
    const drawX = (-starfield.currentScrollX * 0.86 - surfaceLeftInSky) * s;
    const drawY = (-starfield.currentScrollY * 0.86 - surfaceTopInSky) * s;

    ctx.drawImage(
      frostedBmp.canvas,
      drawX,
      drawY,
      frostedBmp.width * s,
      frostedBmp.height * s
    );
  }

  mountCards(cards = []) {
    if (!this.contentSlot) return;
    this.contentSlot.innerHTML = '';
    const frag = document.createDocumentFragment();
    cards.forEach((item) => {
      if (item instanceof Node) {
        frag.appendChild(item);
      } else if (item && typeof item === 'object') {
        const card = document.createElement('article');
        card.className = 'extensible-demo-widget';
        if (typeof item.onClick === 'function') {
          card.dataset.interactive = 'true';
          card.style.cursor = 'pointer';
          card.addEventListener('click', item.onClick);
        }
        const head = document.createElement('div');
        head.className = 'widget-head';
        const titleEl = document.createElement('strong');
        titleEl.textContent = item.title || '';
        const metaEl = document.createElement('span');
        metaEl.className = 'widget-meta';
        metaEl.textContent = item.meta || '';
        head.appendChild(titleEl);
        head.appendChild(metaEl);

        const bodyEl = document.createElement('p');
        bodyEl.className = 'widget-body';
        bodyEl.textContent = item.desc || '';

        card.appendChild(head);
        card.appendChild(bodyEl);
        frag.appendChild(card);
      }
    });
    this.contentSlot.appendChild(frag);
  }

  clearCards() {
    if (this.contentSlot) {
      this.contentSlot.innerHTML = '';
    }
  }

  bindEvents() {
    this.pullHandle.addEventListener('pointerdown', (e) => {
      e.stopPropagation();
      this.isPulling = true;
      this.isSnapping = false;
      this.pullStartY = e.clientY;
      this.pullStartRatio = this.visualRatio;
      this.wrapper.classList.add('resizing');
      this.pullHandle.setPointerCapture(e.pointerId);
      if (this.onPullStateChange) this.onPullStateChange(true);
    });

    this.pullHandle.addEventListener('pointermove', (e) => {
      if (!this.isPulling) return;
      const shellH = this.geometry.cachedShellH || 780;
      const deltaY = this.pullStartY - e.clientY;
      this.applyRatio(this.pullStartRatio + (deltaY / shellH) * 100, { immediate: true });
    });

    const endPull = (e) => {
      if (!this.isPulling) return;
      this.isPulling = false;
      this.wrapper.classList.remove('resizing');
      if (e && this.pullHandle.hasPointerCapture(e.pointerId)) {
        this.pullHandle.releasePointerCapture(e.pointerId);
      }
      const snapTarget = this.visualRatio > CONFIG.GLASS.SNAP_THRESHOLD
        ? CONFIG.GLASS.RATIO_FULL
        : CONFIG.GLASS.RATIO_HALF;
      this.applyRatio(snapTarget, { immediate: false });
      if (this.onPullStateChange) this.onPullStateChange(false);
    };

    this.pullHandle.addEventListener('pointerup', endPull);
    this.pullHandle.addEventListener('pointercancel', endPull);
  }
}

/**
 * O(1) 零分配 64×48 擦雾空间网格覆盖率追踪器（消除任何 GPU->CPU getImageData 读回与 1px 抖动假解锁）
 */
class FrostWipeGridBitset {
  constructor(cols = 64, rows = 48) {
    this.cols = cols;
    this.rows = rows;
    this.cells = new Uint8Array(cols * rows);
    this.coveredCount = 0;
  }

  reset() {
    this.cells.fill(0);
    this.coveredCount = 0;
  }

  stampSegment(x0, y0, x1, y1, radius, stageW, stageH) {
    if (stageW <= 0 || stageH <= 0 || radius <= 0) return;
    const dist = Math.hypot(x1 - x0, y1 - y0);
    const steps = Math.max(1, Math.ceil(dist / Math.max(6, radius * 0.45)));
    const cellW = stageW / this.cols;
    const cellH = stageH / this.rows;
    const rSq = radius * radius;
    for (let s = 0; s <= steps; s += 1) {
      const t = s / steps;
      const x = x0 + (x1 - x0) * t;
      const y = y0 + (y1 - y0) * t;
      const c0 = Math.max(0, Math.floor((x - radius) / cellW));
      const c1 = Math.min(this.cols - 1, Math.floor((x + radius) / cellW));
      const r0 = Math.max(0, Math.floor((y - radius) / cellH));
      const r1 = Math.min(this.rows - 1, Math.floor((y + radius) / cellH));
      for (let r = r0; r <= r1; r += 1) {
        const dy = (r + 0.5) * cellH - y;
        const rowOff = r * this.cols;
        for (let c = c0; c <= c1; c += 1) {
          const idx = rowOff + c;
          if (this.cells[idx] === 1) continue;
          const dx = (c + 0.5) * cellW - x;
          if (dx * dx + dy * dy <= rSq) {
            this.cells[idx] = 1;
            this.coveredCount += 1;
          }
        }
      }
    }
  }

  bandCoverageRatio(yMin, yMax, stageH) {
    if (stageH <= 0) return 0;
    const cellH = stageH / this.rows;
    const r0 = Math.max(0, Math.floor(yMin / cellH));
    const r1 = Math.min(this.rows - 1, Math.ceil(yMax / cellH));
    if (r1 < r0) return 0;
    let covered = 0;
    const cStart = 2;
    const cEnd = this.cols - 3;
    const total = (r1 - r0 + 1) * Math.max(1, cEnd - cStart + 1);
    for (let r = r0; r <= r1; r += 1) {
      const rowOff = r * this.cols;
      for (let c = cStart; c <= cEnd; c += 1) {
        covered += this.cells[rowOff + c];
      }
    }
    return covered / total;
  }
}

/* =========================================================================
   模块 4：FrostObservationController (零重复星空重绘 + 零同步回流擦雾观察窗引擎)
   核心升级：
   1. 彻底移除每帧重绘第二遍全屏星空的 sharpSkyBuffer，直接从已渲染好的主星空画布按视窗区域 GPU Blit；
   2. 空闲态 (IDLE) 仅清空一次透明画布即休眠跳过，绝不每帧 clearRect 污染合成层；
   3. 几何与卡片测量结果全量内存缓存（ResizeObserver + MutationObserver），rAF 与 pointermove 内零回流。
   ========================================================================= */
class FrostObservationController {
  constructor({
    ticketShell,
    glassSheetWrapper,
    frostWipeStage,
    glassFoldViewport,
    wipedApertureCanvas,
    glassContentSlot,
    scrollAxisHint,
    starfieldEngine,
    geometryRenderer
  }) {
    this.ticketShell = ticketShell;
    this.glassWrapper = glassSheetWrapper;
    this.stage = frostWipeStage;
    this.foldViewport = glassFoldViewport;
    this.canvas = wipedApertureCanvas;
    this.ctx = wipedApertureCanvas.getContext('2d');
    this.contentSlot = glassContentSlot;
    this.scrollAxisHint = scrollAxisHint;
    this.starfield = starfieldEngine;
    this.geometry = geometryRenderer || null;
    this.glassController = null;

    this.externalLensProvider = null;

    this.bufferW = 340;
    this.bufferH = 540;
    this.dpr = 2;
    this.maskDpr = 1.5;
    this.isCanvasCleared = false;
    this.wipeGrid = new FrostWipeGridBitset(64, 48);
    this.peepholeEnabled = PlanetariumCacheHub.getPeepholeEnabled();
    this.peepholeStayMs = PlanetariumCacheHub.getPeepholeStayMs();

    // 缓存的零回流几何指标
    this.stageOffsetLeftInShell = 4;
    this.stageTopInSurface = 55;
    this.stageFixedH = 480;
    this.cachedContentHeight = 0;
    this.cachedCards = [];
    this.activeStageClientLeft = 0;
    this.activeStageClientTop = 0;

    this.foldedContentScrollY = 0;
    this.lastAppliedFoldY = 0;
    this.lastPartedState = false;
    this.isPullingGlass = false;
    this.cardPhysicsMap = new WeakMap();

    this.wipeMaskCanvas = document.createElement('canvas');
    this.wipeMaskCtx = this.wipeMaskCanvas.getContext('2d');
    this.winCompBuffer = document.createElement('canvas');
    this.winCompCtx = this.winCompBuffer.getContext('2d');

    this.state = {
      phase: 'IDLE',
      centerY: 120,
      clarity: 0,
      targetClarity: 0,
      openRatio: 0,
      targetOpenRatio: 0,
      awakeningProgress: 0,
      borderReveal: 0,
      stayRemainingMs: 0,
      isScrollingSky: false
    };

    this.brush = { x: 0, y: 0, targetX: 0, targetY: 0, active: false };
    this.pointerId = null;
    this.gestureCtx = null;

    if (typeof MutationObserver !== 'undefined' && this.contentSlot) {
      this.slotObserver = new MutationObserver(() => this.refreshCardMetricsCache());
      this.slotObserver.observe(this.contentSlot, { childList: true, subtree: true });
    }

    this.bindEvents();
  }

  attachGlassController(glassController) {
    this.glassController = glassController;
  }

  setExternalLensProvider(provider) {
    this.externalLensProvider = provider || null;
  }

  setGlassPulling(pulling) {
    this.isPullingGlass = Boolean(pulling);
    if (!this.isPullingGlass && (this.state.phase === 'LOCKED' || this.state.phase === 'AWAKENING')) {
      this.state.stayRemainingMs = Math.max(this.state.stayRemainingMs, 4500);
    }
  }

  isLocked() {
    return (
      this.state.phase === 'CREATING' ||
      this.state.phase === 'AWAKENING' ||
      this.state.phase === 'LOCKED'
    );
  }

  getVisibleStageHeight() {
    const translateY = this.glassController ? this.glassController.currentTranslateY : 0;
    return Math.max(64, this.stageFixedH - translateY);
  }

  getStageTopInShell() {
    const maxTop = this.glassController ? this.glassController.maxTopPx : 110;
    const translateY = this.glassController ? this.glassController.currentTranslateY : 0;
    return maxTop + translateY + this.stageTopInSurface;
  }

  refreshCardMetricsCache() {
    if (!this.contentSlot) {
      this.cachedCards = [];
      this.cachedContentHeight = 0;
      return;
    }
    const children = this.contentSlot.children;
    const list = [];
    for (let i = 0; i < children.length; i++) {
      const el = children[i];
      list.push({
        el,
        offsetTop: el.offsetTop,
        height: el.offsetHeight,
        lastShift: 0
      });
    }
    this.cachedCards = list;
    this.cachedContentHeight = list.length > 0 ? this.contentSlot.scrollHeight : 0;
  }

  getClampedCenterY(rawY) {
    const visibleH = this.getVisibleStageHeight();
    const halfH = CONFIG.FROST.WINDOW_HEIGHT * 0.5 + 10;
    const minCenter = Math.min(halfH, Math.max(36, visibleH * 0.5));
    const maxCenter = Math.max(minCenter, visibleH - halfH);
    return Math.max(minCenter, Math.min(maxCenter, rawY));
  }

  shiftWipeMaskVertically(dy) {
    if (Math.abs(dy) < 0.25) return;
    this.winCompCtx.save();
    this.winCompCtx.globalCompositeOperation = 'copy';
    this.winCompCtx.drawImage(this.wipeMaskCanvas, 0, 0, this.bufferW, this.bufferH);
    this.winCompCtx.restore();

    this.wipeMaskCtx.clearRect(0, 0, this.bufferW, this.bufferH);
    this.wipeMaskCtx.drawImage(this.winCompBuffer, 0, dy, this.bufferW, this.bufferH);
    this.winCompCtx.clearRect(0, 0, this.bufferW, this.bufferH);
  }

  isPointInsideWindow(x, y) {
    if (this.state.phase !== 'LOCKED' && this.state.phase !== 'AWAKENING') return false;
    const padX = 12;
    const winW = Math.max(120, this.bufferW - padX * 2);
    const halfH = CONFIG.FROST.WINDOW_HEIGHT * 0.5;
    return (
      x >= padX - 6 &&
      x <= padX + winW + 6 &&
      y >= this.state.centerY - halfH - 8 &&
      y <= this.state.centerY + halfH + 8
    );
  }

  allocateBuffers(dpr) {
    const targetDpr = Math.max(1.5, Math.min(dpr || this.dpr || 2, 3.5));
    const targetMaskDpr = Math.min(targetDpr, 1.5);
    this.dpr = targetDpr;
    this.maskDpr = targetMaskDpr;
    const shellRect = this.ticketShell.getBoundingClientRect();
    const stageRect = this.stage.getBoundingClientRect();
    const surfaceEl = this.stage.parentElement;
    const surfaceRect = surfaceEl ? surfaceEl.getBoundingClientRect() : stageRect;

    this.stageOffsetLeftInShell = Math.max(0, Math.round(stageRect.left - shellRect.left));
    this.stageTopInSurface = Math.max(32, Math.round(stageRect.top - surfaceRect.top));
    this.stageFixedH = Math.max(180, Math.round(stageRect.height || (shellRect.height * 0.72)));

    const targetW = Math.max(240, Math.round(stageRect.width || (shellRect.width - 8)));
    const targetH = Math.max(240, this.stageFixedH);

    this.refreshCardMetricsCache();

    const targetPxW = Math.round(targetW * targetDpr);
    const targetPxH = Math.round(targetH * targetDpr);
    const maskPxW = Math.round(targetW * targetMaskDpr);
    const maskPxH = Math.round(targetH * targetMaskDpr);
    if (
      this.canvas.width === targetPxW &&
      this.canvas.height === targetPxH &&
      this.wipeMaskCanvas.width === maskPxW &&
      this.wipeMaskCanvas.height === maskPxH &&
      this.winCompBuffer.width === targetPxW &&
      this.winCompBuffer.height === targetPxH
    ) {
      return;
    }

    this.bufferW = targetW;
    this.bufferH = targetH;

    // 主观察窗与合成缓冲对齐满血物理 DPR 保证 REAR SKY 1:1 锐度；擦雾遮罩限制在 <=1.5x 节省 >75% 显存与光栅带宽
    [this.canvas, this.winCompBuffer].forEach((c) => {
      c.width = targetPxW;
      c.height = targetPxH;
    });
    this.wipeMaskCanvas.width = maskPxW;
    this.wipeMaskCanvas.height = maskPxH;

    this.canvas.style.width = `${this.bufferW}px`;
    this.canvas.style.height = `${this.bufferH}px`;

    this.ctx.setTransform(targetDpr, 0, 0, targetDpr, 0, 0);
    this.wipeMaskCtx.setTransform(targetMaskDpr, 0, 0, targetMaskDpr, 0, 0);
    this.winCompCtx.setTransform(targetDpr, 0, 0, targetDpr, 0, 0);
    this.isCanvasCleared = false;

    if (this.state.phase === 'LOCKED') {
      this.wipeMaskCtx.fillStyle = 'rgba(255, 255, 255, 1)';
      this.wipeMaskCtx.fillRect(0, 0, this.bufferW, this.bufferH);
    }
  }

  syncLockUI() {
    const isTransparent = this.state.phase === 'LOCKED';
    this.stage.classList.toggle('window-active-mode', isTransparent);
    if (!isTransparent && this.state.phase !== 'AWAKENING') {
      this.stage.dataset.hoverZone = 'frost';
    }
    if (this.scrollAxisHint) {
      this.scrollAxisHint.classList.toggle('window-scrolling', this.state.isScrollingSky);
    }
  }

  beginCreatingAt(clickX, clickY) {
    const clampedY = this.getClampedCenterY(clickY);

    this.state.phase = 'CREATING';
    this.state.centerY = clampedY;
    this.state.clarity = 0.06;
    this.state.targetClarity = 0.20;
    this.state.openRatio = 0.16;
    this.state.targetOpenRatio = 0.42;
    this.state.awakeningProgress = 0;
    this.state.borderReveal = 0;
    this.state.stayRemainingMs = this.peepholeStayMs;
    this.state.isScrollingSky = false;
    this.isCanvasCleared = false;
    this.wipeGrid.reset();

    this.brush.x = clickX;
    this.brush.y = clickY;
    this.brush.targetX = clickX;
    this.brush.targetY = clickY;
    this.brush.active = true;

    if (this.wipeMaskCanvas.width === 0 || this.winCompBuffer.width === 0) {
      this.allocateBuffers(this.starfield ? this.starfield.dpr : this.dpr);
    }
    this.wipeMaskCtx.clearRect(0, 0, this.bufferW, this.bufferH);
    this.addStrokeToMask(clickX, clickY, clickX + 0.5, clickY);
    this.syncLockUI();
  }

  addStrokeToMask(x0, y0, x1, y1) {
    const ctx = this.wipeMaskCtx;
    ctx.save();
    ctx.lineCap = 'round';
    ctx.lineJoin = 'round';

    ctx.strokeStyle = 'rgba(255, 255, 255, 0.11)';
    ctx.lineWidth = 78;
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x1, y1);
    ctx.stroke();

    ctx.strokeStyle = 'rgba(255, 255, 255, 0.28)';
    ctx.lineWidth = 50;
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x1, y1);
    ctx.stroke();

    ctx.strokeStyle = 'rgba(255, 255, 255, 0.68)';
    ctx.lineWidth = 24;
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x1, y1);
    ctx.stroke();

    const dabR = 44;
    const dab = ctx.createRadialGradient(x1, y1, 0, x1, y1, dabR);
    dab.addColorStop(0, 'rgba(255, 255, 255, 0.24)');
    dab.addColorStop(0.52, 'rgba(255, 255, 255, 0.09)');
    dab.addColorStop(1, 'rgba(255, 255, 255, 0)');
    ctx.fillStyle = dab;
    ctx.beginPath();
    ctx.arc(x1, y1, dabR, 0, Math.PI * 2);
    ctx.fill();

    ctx.restore();
    this.wipeGrid.stampSegment(x0, y0, x1, y1, 28, this.bufferW, this.bufferH);
  }

  transitionToAwakening() {
    if (this.state.phase === 'AWAKENING' || this.state.phase === 'LOCKED') return;
    this.state.phase = 'AWAKENING';
    this.state.targetClarity = 1.0;
    this.state.targetOpenRatio = 1.0;
    this.state.awakeningProgress = 0;
    this.state.borderReveal = 0;
    this.brush.active = false;
    this.syncLockUI();
  }

  finalizeLockOpen() {
    this.state.phase = 'LOCKED';
    this.state.clarity = 1;
    this.state.targetClarity = 1;
    this.state.openRatio = 1;
    this.state.targetOpenRatio = 1;
    this.state.awakeningProgress = 1;
    this.state.stayRemainingMs = this.peepholeStayMs;

    this.wipeMaskCtx.fillStyle = 'rgba(255, 255, 255, 1)';
    this.wipeMaskCtx.fillRect(0, 0, this.bufferW, this.bufferH);
    this.starfield.triggerPulseWave();
    this.syncLockUI();
  }

  resetStayTimer() {
    if (this.state.phase === 'LOCKED' || this.state.phase === 'AWAKENING') {
      this.state.stayRemainingMs = this.peepholeStayMs;
    }
  }

  setPeepholeConfig({ enabled, stayMs } = {}) {
    if (typeof enabled === 'boolean') {
      this.peepholeEnabled = PlanetariumCacheHub.setPeepholeEnabled(enabled);
      if (!this.peepholeEnabled && this.state.phase !== 'IDLE') {
        this.state.phase = 'IDLE';
        this.state.clarity = 0;
        this.state.targetClarity = 0;
        this.state.openRatio = 0;
        this.state.targetOpenRatio = 0;
        this.state.awakeningProgress = 0;
        this.state.borderReveal = 0;
        this.brush.active = false;
        this.wipeGrid.reset();
        this.syncLockUI();
      }
    }
    if (stayMs !== undefined) {
      this.peepholeStayMs = PlanetariumCacheHub.setPeepholeStayMs(stayMs);
      if (this.state.phase === 'LOCKED' || this.state.phase === 'AWAKENING') {
        this.state.stayRemainingMs = this.peepholeStayMs;
      }
    }
  }

  bindEvents() {
    this.stage.addEventListener('pointerdown', (e) => {
      if (e.target.closest('button, a, input, select, textarea, [data-interactive="true"]')) {
        return;
      }

      // 仅在按下瞬间读取一次舞台视口坐标，pointermove 全程纯算术零回流！
      const rect = this.stage.getBoundingClientRect();
      this.activeStageClientLeft = rect.left;
      this.activeStageClientTop = rect.top;
      const x = e.clientX - this.activeStageClientLeft;
      const y = e.clientY - this.activeStageClientTop;

      if (!this.peepholeEnabled && this.cachedCards.length === 0) {
        return;
      }

      this.pointerId = e.pointerId;
      try {
        this.stage.setPointerCapture(e.pointerId);
      } catch (_err) {
        // ignore synthetic events
      }

      if (this.isPointInsideWindow(x, y)) {
        this.state.isScrollingSky = true;
        this.state.stayRemainingMs = this.peepholeStayMs;
        this.stage.dataset.hoverZone = 'lens';
        this.syncLockUI();

        this.gestureCtx = {
          mode: 'SCROLL_LENS_TARGET',
          startClientX: e.clientX,
          startClientY: e.clientY,
          lastClientX: e.clientX,
          lastClientY: e.clientY,
          baseSkyX: this.starfield.targetScrollX,
          baseSkyY: this.starfield.targetScrollY,
          velocityX: 0,
          velocityY: 0
        };
        return;
      }

      this.gestureCtx = {
        mode: 'DETECTING',
        downTime: performance.now(),
        startX: x,
        startY: y,
        lastX: x,
        lastY: y,
        lastClientX: e.clientX,
        lastClientY: e.clientY,
        wipeAccumDist: 0,
        baseFoldScrollY: this.foldedContentScrollY
      };
    });

    this.stage.addEventListener('pointermove', (e) => {
      if (this.pointerId === null) {
        if (this.state.phase === 'LOCKED' || this.state.phase === 'AWAKENING') {
          const shellLeft = this.geometry ? this.geometry.cachedShellLeft : 0;
          const shellTop = this.geometry ? this.geometry.cachedShellTop : 0;
          const hx = e.clientX - (shellLeft + this.stageOffsetLeftInShell);
          const hy = e.clientY - (shellTop + this.getStageTopInShell());
          const nextZone = this.isPointInsideWindow(hx, hy) ? 'lens' : 'frost';
          if (this.stage.dataset.hoverZone !== nextZone) {
            this.stage.dataset.hoverZone = nextZone;
          }
        }
        return;
      }

      if (this.pointerId !== e.pointerId || !this.gestureCtx) return;

      const x = e.clientX - this.activeStageClientLeft;
      const y = e.clientY - this.activeStageClientTop;

      if (this.gestureCtx.mode === 'SCROLL_LENS_TARGET') {
        const deltaX = this.gestureCtx.startClientX - e.clientX;
        const deltaY = this.gestureCtx.startClientY - e.clientY;
        this.gestureCtx.velocityX = this.gestureCtx.lastClientX - e.clientX;
        this.gestureCtx.velocityY = this.gestureCtx.lastClientY - e.clientY;
        this.gestureCtx.lastClientX = e.clientX;
        this.gestureCtx.lastClientY = e.clientY;

        if (this.externalLensProvider && this.externalLensProvider.onDrag) {
          this.externalLensProvider.onDrag(deltaX, deltaY);
        } else {
          this.starfield.setDampedTargetScroll(
            this.gestureCtx.baseSkyX + deltaX * 1.15,
            this.gestureCtx.baseSkyY + deltaY * 1.15
          );
        }

        this.state.stayRemainingMs = this.peepholeStayMs;
        return;
      }

      const dx = x - this.gestureCtx.lastX;
      const dy = y - this.gestureCtx.lastY;
      const stepDist = Math.hypot(dx, dy);
      const totalDx = Math.abs(x - this.gestureCtx.startX);
      const totalDy = Math.abs(y - this.gestureCtx.startY);
      const elapsedMs = performance.now() - this.gestureCtx.downTime;

      if (this.gestureCtx.mode === 'DETECTING') {
        if (this.peepholeEnabled && elapsedMs <= CONFIG.FROST.DETECT_WINDOW_MS && totalDx > 8 && totalDx >= totalDy * 0.72) {
          this.gestureCtx.mode = 'WIPING_CREATE';
          this.beginCreatingAt(this.gestureCtx.startX, this.gestureCtx.startY);
          this.brush.targetX = x;
          this.brush.targetY = y;
          this.gestureCtx.wipeAccumDist += stepDist;
        } else if (totalDy > 14 && totalDy > totalDx * 1.4 && this.cachedCards.length > 0) {
          this.gestureCtx.mode = 'SCROLL_FOLDED_CONTENT';
        }
      } else if (this.gestureCtx.mode === 'WIPING_CREATE') {
        this.brush.targetX = x;
        this.brush.targetY = y;
        this.gestureCtx.wipeAccumDist += stepDist;
        this.wipeGrid.stampSegment(this.gestureCtx.lastX, this.gestureCtx.lastY, x, y, 26, this.bufferW, this.bufferH);

        const bandCoverage = this.wipeGrid.bandCoverageRatio(
          this.state.centerY - CONFIG.FROST.WINDOW_HEIGHT * 0.42,
          this.state.centerY + CONFIG.FROST.WINDOW_HEIGHT * 0.42,
          this.bufferH
        );
        const spatialGate = Math.min(1, bandCoverage / 0.18);
        const normDist = Math.min(1, this.gestureCtx.wipeAccumDist / CONFIG.FROST.REQUIRED_WIPE_DIST) * (0.28 + 0.72 * spatialGate);
        const dampedProgress = 1 - Math.pow(1 - normDist, 1.65);

        this.state.targetClarity = Math.min(0.94, 0.16 + dampedProgress * 0.78);
        this.state.targetOpenRatio = Math.min(1.0, 0.42 + dampedProgress * 0.58);

        if (normDist >= 0.96 && bandCoverage >= 0.16) {
          this.transitionToAwakening();
          this.gestureCtx.mode = 'SCROLL_LENS_TARGET';
          this.gestureCtx.startClientX = e.clientX;
          this.gestureCtx.startClientY = e.clientY;
          this.gestureCtx.lastClientX = e.clientX;
          this.gestureCtx.lastClientY = e.clientY;
          this.gestureCtx.baseSkyX = this.starfield.targetScrollX;
          this.gestureCtx.baseSkyY = this.starfield.targetScrollY;
          this.gestureCtx.velocityX = 0;
          this.gestureCtx.velocityY = 0;
          this.state.isScrollingSky = true;
          this.syncLockUI();
        }
      } else if (this.gestureCtx.mode === 'SCROLL_FOLDED_CONTENT') {
        const visibleH = this.getVisibleStageHeight();
        const maxFoldScroll = Math.max(0, this.cachedContentHeight - visibleH + 24);
        const deltaY = this.gestureCtx.startY - y;
        this.foldedContentScrollY = Math.max(0, Math.min(maxFoldScroll, this.gestureCtx.baseFoldScrollY + deltaY));
      }

      this.gestureCtx.lastX = x;
      this.gestureCtx.lastY = y;
    });

    const finishPointer = (e) => {
      if (this.pointerId !== e.pointerId) return;
      try {
        if (this.stage.hasPointerCapture(e.pointerId)) {
          this.stage.releasePointerCapture(e.pointerId);
        }
      } catch (_err) {
        // ignore synthetic events
      }

      if (this.gestureCtx) {
        if (this.gestureCtx.mode === 'WIPING_CREATE') {
          this.brush.active = false;
          const bandCoverage = this.wipeGrid.bandCoverageRatio(
            this.state.centerY - CONFIG.FROST.WINDOW_HEIGHT * 0.42,
            this.state.centerY + CONFIG.FROST.WINDOW_HEIGHT * 0.42,
            this.bufferH
          );
          if (this.state.targetClarity >= CONFIG.FROST.MIN_COMMIT_CLARITY && bandCoverage >= 0.12) {
            this.transitionToAwakening();
          } else {
            this.state.phase = 'REFOGGING';
            this.syncLockUI();
          }
        } else if (this.gestureCtx.mode === 'SCROLL_LENS_TARGET') {
          if (!this.externalLensProvider) {
            this.starfield.applyMomentumScroll(
              (this.gestureCtx.velocityX || 0) * 3.0,
              (this.gestureCtx.velocityY || 0) * 3.0
            );
          }
          this.state.isScrollingSky = false;
          this.state.stayRemainingMs = this.peepholeStayMs;
          this.syncLockUI();
        }
      }

      this.pointerId = null;
      this.gestureCtx = null;
    };

    this.stage.addEventListener('pointerup', finishPointer);
    this.stage.addEventListener('pointercancel', finishPointer);
    this.stage.addEventListener('lostpointercapture', (e) => {
      if (this.pointerId !== null && e.pointerId === this.pointerId) {
        finishPointer(e);
      }
    });
  }

  update(dt, dtMs) {
    if (this.state.phase !== 'IDLE') {
      const clampedY = this.getClampedCenterY(this.state.centerY);
      if (Math.abs(clampedY - this.state.centerY) > 0.25) {
        const dyShift = clampedY - this.state.centerY;
        this.state.centerY = clampedY;
        this.brush.y += dyShift;
        this.brush.targetY += dyShift;
        if (this.state.phase === 'CREATING' || this.state.phase === 'AWAKENING') {
          this.shiftWipeMaskVertically(dyShift);
        }
      }
    }

    if (this.state.phase === 'CREATING') {
      this.state.borderReveal = 0;
      if (this.brush.active) {
        const prevX = this.brush.x;
        const prevY = this.brush.y;
        this.brush.x += (this.brush.targetX - this.brush.x) * CONFIG.FROST.BRUSH_DAMPING;
        this.brush.y += (this.brush.targetY - this.brush.y) * CONFIG.FROST.BRUSH_DAMPING;
        if (Math.hypot(this.brush.x - prevX, this.brush.y - prevY) > 0.2) {
          this.addStrokeToMask(prevX, prevY, this.brush.x, this.brush.y);
        }
        const desiredCenterY = this.getClampedCenterY(this.brush.y);
        this.state.centerY += (desiredCenterY - this.state.centerY) * Math.min(1, dt * 5.5);
      }
      this.state.clarity += (this.state.targetClarity - this.state.clarity) * Math.min(1, dt * CONFIG.FROST.CLARITY_LERP_SPEED);
      this.state.openRatio += (this.state.targetOpenRatio - this.state.openRatio) * Math.min(1, dt * (CONFIG.FROST.CLARITY_LERP_SPEED + 1.2));
    } else if (this.state.phase === 'AWAKENING') {
      this.state.borderReveal = 0;
      this.state.clarity = Math.min(1, this.state.clarity + dt * CONFIG.FROST.AWAKENING_SPEED);
      this.state.openRatio = Math.min(1, this.state.openRatio + dt * (CONFIG.FROST.AWAKENING_SPEED * 1.4));
      this.state.awakeningProgress = Math.min(1, this.state.awakeningProgress + dt * (CONFIG.FROST.AWAKENING_SPEED * 1.35));

      const ease = 1 - Math.pow(1 - this.state.awakeningProgress, 2.2);
      const bloomCx = this.bufferW * 0.5;
      const bloomCy = this.state.centerY;
      const rx = Math.max(48, 64 + ease * (this.bufferW * 0.68));
      const ry = Math.max(34, 34 + ease * (CONFIG.FROST.WINDOW_HEIGHT * 0.88));

      this.wipeMaskCtx.save();
      this.wipeMaskCtx.translate(bloomCx, bloomCy);
      this.wipeMaskCtx.scale(1, ry / rx);
      const bloomGrad = this.wipeMaskCtx.createRadialGradient(0, 0, rx * 0.18, 0, 0, rx);
      bloomGrad.addColorStop(0, `rgba(255, 255, 255, ${Math.min(1, dt * 4.4).toFixed(3)})`);
      bloomGrad.addColorStop(0.66, `rgba(255, 255, 255, ${Math.min(1, dt * 2.8).toFixed(3)})`);
      bloomGrad.addColorStop(1, 'rgba(255, 255, 255, 0)');
      this.wipeMaskCtx.fillStyle = bloomGrad;
      this.wipeMaskCtx.beginPath();
      this.wipeMaskCtx.arc(0, 0, rx, 0, Math.PI * 2);
      this.wipeMaskCtx.fill();
      this.wipeMaskCtx.restore();

      if (this.state.clarity >= 0.992 && this.state.awakeningProgress >= 0.96) {
        this.finalizeLockOpen();
      }
    } else if (this.state.phase === 'LOCKED') {
      this.state.borderReveal = Math.min(1, this.state.borderReveal + dt * 4.2);

      if (!this.state.isScrollingSky && !this.isPullingGlass) {
        this.state.stayRemainingMs -= dtMs;
      }
      if (this.state.stayRemainingMs <= 0) {
        this.state.phase = 'REFOGGING';
        this.syncLockUI();
      }
    } else if (this.state.phase === 'REFOGGING') {
      this.state.borderReveal = Math.max(0, this.state.borderReveal - dt * 5.4);
      this.state.clarity = Math.max(0, this.state.clarity - dt * CONFIG.FROST.REFOG_CLARITY_SPEED);
      this.state.openRatio = Math.max(0, this.state.openRatio - dt * CONFIG.FROST.REFOG_CLOSE_SPEED);
      if (this.state.openRatio <= 0.01 && this.state.clarity <= 0.01) {
        this.state.phase = 'IDLE';
        this.state.clarity = 0;
        this.state.openRatio = 0;
        this.state.awakeningProgress = 0;
        this.state.borderReveal = 0;
        this.syncLockUI();
      }
    }

    this.updateSlotAvoidance(dt);
  }

  updateSlotAvoidance(dt) {
    // 零卡片快速短路：默认无卡片时 0.000ms 直接返回，绝不触发任何 DOM 读写或数组分配！
    if (this.cachedCards.length === 0) {
      if (this.lastPartedState && this.foldViewport) {
        this.foldViewport.classList.remove('window-parted');
        this.lastPartedState = false;
      }
      return;
    }

    const visibleH = this.getVisibleStageHeight();
    const maxFoldScroll = Math.max(0, this.cachedContentHeight - visibleH + 24);
    if (this.foldedContentScrollY > maxFoldScroll) {
      this.foldedContentScrollY += (maxFoldScroll - this.foldedContentScrollY) * Math.min(1, (dt || 0.016) * 14);
      if (Math.abs(this.foldedContentScrollY - maxFoldScroll) < 0.5) {
        this.foldedContentScrollY = maxFoldScroll;
      }
    }

    if (Math.abs(this.foldedContentScrollY - this.lastAppliedFoldY) > 0.05) {
      this.lastAppliedFoldY = this.foldedContentScrollY;
      this.contentSlot.style.transform = `translate3d(0, ${(-this.foldedContentScrollY).toFixed(1)}px, 0)`;
    }

    const padTop = CONFIG.FROST.VIEWPORT_PAD_TOP;
    const stackGap = CONFIG.FROST.CARD_STACK_GAP;
    const isWindowActive = (
      this.state.phase === 'CREATING' ||
      this.state.phase === 'AWAKENING' ||
      this.state.phase === 'LOCKED' ||
      (this.state.phase === 'REFOGGING' && this.state.openRatio > 0.16)
    );

    const effectiveRatio = (this.state.phase === 'CREATING' || this.state.phase === 'AWAKENING' || this.state.phase === 'LOCKED')
      ? Math.max(0.92, this.state.openRatio)
      : this.state.openRatio;

    const halfClearance = (CONFIG.FROST.WINDOW_HEIGHT * 0.5 + CONFIG.FROST.AVOID_SAFETY_GAP) * effectiveRatio;
    const bandTop = this.state.centerY - halfClearance;
    const bandBottom = this.state.centerY + halfClearance;

    const count = this.cachedCards.length;
    for (let i = 0; i < count; i++) {
      const c = this.cachedCards[i];
      c.natTop = padTop + c.offsetTop - this.foldedContentScrollY;
      c.natBot = c.natTop + c.height;
      c.natMid = c.natTop + c.height * 0.5;
      c.targetShift = 0;
    }

    if (isWindowActive) {
      let splitIdx = count;
      for (let i = 0; i < count; i++) {
        if (this.cachedCards[i].natMid >= this.state.centerY) {
          splitIdx = i;
          break;
        }
      }

      for (let i = splitIdx - 1; i >= 0; i--) {
        const cur = this.cachedCards[i];
        const ceilingLimit = (i === splitIdx - 1)
          ? bandTop
          : (this.cachedCards[i + 1].natTop + this.cachedCards[i + 1].targetShift - stackGap);
        const desiredBot = Math.min(cur.natBot, ceilingLimit);
        cur.targetShift = desiredBot - cur.natBot;
      }

      for (let i = splitIdx; i < count; i++) {
        const cur = this.cachedCards[i];
        const floorLimit = (i === splitIdx)
          ? bandBottom
          : (this.cachedCards[i - 1].natBot + this.cachedCards[i - 1].targetShift + stackGap);
        const desiredTop = Math.max(cur.natTop, floorLimit);
        cur.targetShift = desiredTop - cur.natTop;
      }
    }

    let anyDisplaced = false;
    const stepDt = Math.min(0.033, Math.max(0.004, dt || 0.016));

    for (let i = 0; i < count; i++) {
      const item = this.cachedCards[i];
      let phys = this.cardPhysicsMap.get(item.el);
      if (!phys) {
        phys = { y: 0, vy: 0 };
        this.cardPhysicsMap.set(item.el, phys);
      }

      if (isWindowActive) {
        const stiffness = 240;
        const damping = 26;
        const accel = (item.targetShift - phys.y) * stiffness - phys.vy * damping;
        phys.vy += accel * stepDt;
        phys.y += phys.vy * stepDt;
      } else if (phys.y < -0.35 || (Math.abs(phys.y) <= 0.35 && phys.vy < -6)) {
        const gravity = 1080;
        phys.vy += gravity * stepDt;
        phys.y += phys.vy * stepDt;
        if (phys.y >= 0) {
          phys.y = 0;
          phys.vy = phys.vy > 48 ? -phys.vy * 0.26 : 0;
        }
      } else if (phys.y > 0.35 || Math.abs(phys.vy) > 4) {
        const accel = (0 - phys.y) * 165 - phys.vy * 18;
        phys.vy += accel * stepDt;
        phys.y += phys.vy * stepDt;
        if (Math.abs(phys.y) < 0.25 && Math.abs(phys.vy) < 3) {
          phys.y = 0;
          phys.vy = 0;
        }
      } else {
        phys.y = 0;
        phys.vy = 0;
      }

      const nextShift = Math.abs(phys.y) > 0.2 ? phys.y : 0;
      if (nextShift !== 0) anyDisplaced = true;
      if (Math.abs(nextShift - item.lastShift) > 0.05) {
        item.lastShift = nextShift;
        item.el.style.transform = nextShift !== 0 ? `translate3d(0, ${nextShift.toFixed(2)}px, 0)` : '';
      }
    }

    if (this.foldViewport && anyDisplaced !== this.lastPartedState) {
      this.lastPartedState = anyDisplaced;
      this.foldViewport.classList.toggle('window-parted', anyDisplaced);
    }
  }

  traceChamferRect(ctx, x, y, w, h, c) {
    const r = Math.min(c, w * 0.25, h * 0.25);
    ctx.beginPath();
    ctx.moveTo(x + r, y);
    ctx.lineTo(x + w - r, y);
    ctx.lineTo(x + w, y + r);
    ctx.lineTo(x + w, y + h - r);
    ctx.lineTo(x + w - r, y + h);
    ctx.lineTo(x + r, y + h);
    ctx.lineTo(x, y + h - r);
    ctx.lineTo(x, y + r);
    ctx.closePath();
  }

  render(now) {
    if (this.state.phase === 'IDLE' || this.state.openRatio <= 0.01) {
      if (!this.isCanvasCleared) {
        this.ctx.clearRect(0, 0, this.bufferW, this.bufferH);
        this.isCanvasCleared = true;
      }
      return;
    }

    if (this.wipeMaskCanvas.width === 0 || this.winCompBuffer.width === 0) {
      this.allocateBuffers(this.starfield ? this.starfield.dpr : this.dpr);
    }

    this.isCanvasCleared = false;
    this.ctx.clearRect(0, 0, this.bufferW, this.bufferH);

    const offsetLeft = this.stageOffsetLeftInShell;
    const offsetTop = this.getStageTopInShell();

    const padX = 12;
    const winW = Math.max(120, this.bufferW - padX * 2);
    const winH = CONFIG.FROST.WINDOW_HEIGHT;
    const winX = padX;
    const winY = this.state.centerY - winH * 0.5;
    const chamfer = 9;
    const c = Math.max(0, Math.min(1, this.state.clarity));

    // 计算当前观察窗或擦雾笔触的有效局部包络区，避免操作整张全屏画布
    const activePad = this.state.phase === 'CREATING' ? 72 : 34;
    const boxY0 = Math.max(0, Math.floor(winY - activePad));
    const boxY1 = Math.min(this.bufferH, Math.ceil(winY + winH + activePad));
    const boxH = Math.max(1, boxY1 - boxY0);

    this.winCompCtx.clearRect(0, boxY0, this.bufferW, boxH);
    this.winCompCtx.save();

    if (this.state.phase === 'LOCKED' || this.state.phase === 'REFOGGING') {
      this.traceChamferRect(this.winCompCtx, winX, winY, winW, winH, chamfer);
      this.winCompCtx.clip();
    } else if (this.state.phase === 'AWAKENING') {
      const expandPad = (1 - this.state.awakeningProgress) * 28;
      this.traceChamferRect(
        this.winCompCtx,
        Math.max(0, winX - expandPad * 0.45),
        Math.max(0, winY - expandPad),
        Math.min(this.bufferW, winW + expandPad * 0.9),
        Math.min(this.bufferH, winH + expandPad * 2),
        chamfer + expandPad * 0.8
      );
      this.winCompCtx.clip();
    } else {
      this.winCompCtx.beginPath();
      this.winCompCtx.rect(0, boxY0, this.bufferW, boxH);
      this.winCompCtx.clip();
    }

    const blitSharpSkyIntoComp = () => {
      if (this.externalLensProvider && this.externalLensProvider.render) {
        this.externalLensProvider.render(this.winCompCtx, { winX, winY, winW, winH, now });
      } else {
        // 直接复用本帧刚刚渲染好的主星空画布（零二次全屏重绘！）
        const skyDpr = this.starfield.dpr || 2;
        const srcX = Math.max(0, (offsetLeft) * skyDpr);
        const srcY = Math.max(0, (offsetTop + boxY0) * skyDpr);
        const srcW = Math.min(this.starfield.canvas.width - srcX, this.bufferW * skyDpr);
        const srcH = Math.min(this.starfield.canvas.height - srcY, boxH * skyDpr);
        if (srcW > 0 && srcH > 0) {
          this.winCompCtx.drawImage(
            this.starfield.canvas,
            srcX,
            srcY,
            srcW,
            srcH,
            0,
            boxY0,
            srcW / skyDpr,
            srcH / skyDpr
          );
        }
      }
    };

    if (c < 0.995) {
      const frostedBmp = this.starfield.ensureFrostedSkyBitmap(this.starfield.activeChartId);
      if (frostedBmp) {
        this.winCompCtx.globalAlpha = 1;
        this.winCompCtx.drawImage(
          frostedBmp.canvas,
          -this.starfield.currentScrollX * 0.86 - offsetLeft,
          -this.starfield.currentScrollY * 0.86 - offsetTop,
          frostedBmp.width,
          frostedBmp.height
        );
      }

      this.winCompCtx.globalAlpha = Math.pow(c, 1.48);
      blitSharpSkyIntoComp();

      const mistAlpha = (1 - c) * 0.64;
      this.winCompCtx.globalAlpha = 1;
      this.winCompCtx.fillStyle = `hsla(214, 42%, 73%, ${mistAlpha.toFixed(3)})`;
      this.winCompCtx.fillRect(0, boxY0, this.bufferW, boxH);
    } else {
      this.winCompCtx.globalAlpha = 1;
      blitSharpSkyIntoComp();
    }

    if (this.state.phase === 'CREATING' || this.state.phase === 'AWAKENING') {
      this.winCompCtx.globalCompositeOperation = 'destination-in';
      const maskDpr = this.maskDpr || this.dpr;
      this.winCompCtx.drawImage(
        this.wipeMaskCanvas,
        0,
        boxY0 * maskDpr,
        this.bufferW * maskDpr,
        boxH * maskDpr,
        0,
        boxY0,
        this.bufferW,
        boxH
      );
    } else if (this.state.phase === 'REFOGGING') {
      this.winCompCtx.globalCompositeOperation = 'destination-in';
      const fadeAlpha = Math.min(1, this.state.openRatio * 1.15);
      this.winCompCtx.fillStyle = `rgba(255, 255, 255, ${fadeAlpha.toFixed(3)})`;
      this.winCompCtx.fillRect(winX, winY, winW, winH);
    }
    this.winCompCtx.restore();

    const dpr = this.dpr;
    this.ctx.drawImage(
      this.winCompBuffer,
      0,
      boxY0 * dpr,
      this.bufferW * dpr,
      boxH * dpr,
      0,
      boxY0,
      this.bufferW,
      boxH
    );

    if (this.state.borderReveal > 0.01) {
      const frameAlpha = this.state.borderReveal;
      this.ctx.save();
      this.traceChamferRect(this.ctx, winX, winY, winW, winH, chamfer);
      this.ctx.strokeStyle = `hsla(192, 88%, 86%, ${(frameAlpha * 0.76).toFixed(3)})`;
      this.ctx.lineWidth = 1.2;
      this.ctx.stroke();

      if (this.state.phase === 'LOCKED') {
        const stayRatio = Math.max(0, Math.min(1, this.state.stayRemainingMs / CONFIG.FROST.STAY_DURATION_MS));
        const barW = (winW - chamfer * 2) * stayRatio;

        this.ctx.strokeStyle = `hsla(192, 92%, 88%, ${(frameAlpha * 0.88).toFixed(3)})`;
        this.ctx.lineWidth = 1.8;
        this.ctx.beginPath();
        this.ctx.moveTo(winX + chamfer, winY);
        this.ctx.lineTo(winX + chamfer + barW, winY);
        this.ctx.stroke();

        this.ctx.font = '500 7.5px "JetBrains Mono", Consolas, monospace';
        this.ctx.fillStyle = `hsla(194, 82%, 88%, ${(frameAlpha * 0.82).toFixed(3)})`;
        this.ctx.fillText(`REAR SKY 1:1 // ${(this.state.stayRemainingMs / 1000).toFixed(1)}s`, winX + 10, winY + 13);

        this.ctx.fillStyle = this.state.isScrollingSky
          ? `hsla(192, 95%, 92%, ${(frameAlpha * 0.95).toFixed(3)})`
          : `hsla(212, 55%, 82%, ${(frameAlpha * 0.68).toFixed(3)})`;
        this.ctx.textAlign = 'right';
        const rightHint = this.starfield.getActiveChart().scrollAxis === 'horizontal'
          ? '↔ 左右滑动操控后方星图'
          : '↕ 滑动操控后方星图';
        this.ctx.fillText(rightHint, winX + winW - 10, winY + winH - 7);
      }
      this.ctx.restore();
    }
  }
}

/* =========================================================================
   模块 5：StarfieldEngine (星系群密度着色 + 独立解耦的饱满主星体与短星芒渲染引擎)
   ========================================================================= */
class StarfieldEngine {
  constructor({ skyStage, skyCanvas, scrollAxisModeLabel, scrollDeclinationText, catalogLib }) {
    this.skyStage = skyStage;
    this.canvas = skyCanvas;
    this.ctx = skyCanvas.getContext('2d');
    this.axisModeEl = scrollAxisModeLabel;
    this.declinationEl = scrollDeclinationText;
    this.lib = catalogLib;

    this.cw = 0;
    this.ch = 0;
    this.dpr = Math.min(Math.max(window.devicePixelRatio || 1.5, 1.5), 2.0);
    this.cachedStageLeft = 0;
    this.cachedStageTop = 0;

    this.activeChartId = PlanetariumCacheHub.getState('activeChartId', 'cygnus-main') || 'cygnus-main';

    this.targetScrollX = 0;
    this.currentScrollX = 0;
    this.targetScrollY = 0;
    this.currentScrollY = 0;
    this.scrollVelocityX = 0;
    this.scrollVelocityY = 0;

    // 多级离屏位图与 Sprite 图集缓存池
    this.chartBitmaps = new Map();
    this.frostedSkyBitmaps = new Map();
    this.chartBreathingMap = new Map();
    this.chartStarLookup = new Map();
    this.starSpriteCache = new Map();
    this.starLabelCache = new Map();
    this.brightBreathingSprite = null;
    this.meteorHeadSprite = null;
    this.planetBitmap = null;
    this.moonBitmap = null;

    this.lastAxisLabelText = '';
    this.lastDeclinationLabelText = '';

    this.meteors = [];
    this.pulseWaves = [];
    this.pointerPos = { x: -9999, y: -9999, active: false };

    this.isDraggingScroll = false;
    this.dragStartX = 0;
    this.dragStartY = 0;
    this.dragBaseX = 0;
    this.dragBaseY = 0;
    this.lastPointerX = 0;
    this.lastPointerY = 0;

    this.bindEvents();
  }

  getActiveChart() {
    return this.lib.getChart(this.activeChartId) || this.lib.listCharts()[0];
  }

  getChartDimensions(chartId = this.activeChartId) {
    const chart = this.lib.getChart(chartId) || this.getActiveChart();
    const wf = (chart && chart.extent && chart.extent.widthFactor) || 1.0;
    const hf = (chart && chart.extent && chart.extent.heightFactor) || 1.92;
    const totalW = Math.round(Math.max(this.cw, this.cw * wf));
    const totalH = Math.round(Math.max(this.ch, this.ch * hf));
    return {
      totalW,
      totalH,
      maxScrollX: Math.max(0, totalW - this.cw),
      maxScrollY: Math.max(0, totalH - this.ch),
      axis: (chart && chart.scrollAxis) || 'vertical'
    };
  }

  setActiveChart(chartId, { scrollX = null, scrollY = null } = {}) {
    if (!this.lib.getChart(chartId)) return;
    this.activeChartId = chartId;
    this.ensureChartBitmap(chartId);

    const dims = this.getChartDimensions(chartId);
    this.targetScrollX = scrollX !== null ? Math.max(0, Math.min(1, scrollX)) * dims.maxScrollX : 0;
    this.targetScrollY = scrollY !== null ? Math.max(0, Math.min(1, scrollY)) * dims.maxScrollY : 0;
    this.currentScrollX = this.targetScrollX;
    this.currentScrollY = this.targetScrollY;
    this.triggerPulseWave();
  }

  scrollToNormalized({ x = null, y = null, withPulse = true } = {}) {
    const dims = this.getChartDimensions(this.activeChartId);
    if (x !== null && (dims.axis === 'horizontal' || dims.axis === 'both')) {
      this.targetScrollX = Math.max(0, Math.min(1, x)) * dims.maxScrollX;
    }
    if (y !== null && (dims.axis === 'vertical' || dims.axis === 'both')) {
      this.targetScrollY = Math.max(0, Math.min(1, y)) * dims.maxScrollY;
    }
    if (withPulse) this.triggerPulseWave();
  }

  triggerPulseWave() {
    this.pulseWaves.push({ progress: 0 });
  }

  triggerCelestialPulse() {
    this.meteors.push(
      this.createMeteor({
        x: this.cw * (0.72 + Math.random() * 0.18),
        y: this.ch * 0.06 + this.currentScrollY * 0.35,
        vx: -5.8,
        vy: 2.8,
        len: 145,
        alpha: 1,
        maxLife: 72,
        delay: 0,
        isSpecial: true
      }),
      this.createMeteor({
        x: this.cw * (0.42 + Math.random() * 0.16),
        y: this.ch * 0.04 + this.currentScrollY * 0.35,
        vx: -5.2,
        vy: 2.5,
        len: 120,
        alpha: 0.94,
        maxLife: 68,
        delay: 10,
        isSpecial: true
      })
    );
    this.triggerPulseWave();
  }

  createSeededRandom(seed = 20250308) {
    let s = seed % 2147483647;
    if (s <= 0) s += 2147483646;
    return function () {
      s = (s * 16807) % 2147483647;
      return (s - 1) / 2147483646;
    };
  }

  applyAxisDamping(raw, maxRange) {
    if (maxRange <= 0) return 0;
    if (raw < 0) return Math.tanh(raw / 90) * 38;
    if (raw > maxRange) return maxRange + Math.tanh((raw - maxRange) / 90) * 38;
    return raw;
  }

  setDampedTargetScroll(rawX, rawY) {
    const dims = this.getChartDimensions(this.activeChartId);
    if (dims.axis === 'horizontal' || dims.axis === 'both') {
      this.targetScrollX = this.applyAxisDamping(rawX, dims.maxScrollX);
    }
    if (dims.axis === 'vertical' || dims.axis === 'both') {
      this.targetScrollY = this.applyAxisDamping(rawY, dims.maxScrollY);
    }
  }

  applyMomentumScroll(deltaX, deltaY) {
    const dims = this.getChartDimensions(this.activeChartId);
    if (dims.axis === 'horizontal' || dims.axis === 'both') {
      this.targetScrollX = Math.max(0, Math.min(dims.maxScrollX, this.targetScrollX + deltaX));
    }
    if (dims.axis === 'vertical' || dims.axis === 'both') {
      this.targetScrollY = Math.max(0, Math.min(dims.maxScrollY, this.targetScrollY + deltaY));
    }
  }

  resolveTargetDpr(viewW = this.cw, viewH = this.ch) {
    const raw = window.devicePixelRatio || 2.0;
    const tier = PlanetariumCacheHub.getRenderTier();
    // 保护移动端 Chromium/Skia 单张画布最大边长 <= 7680px（低于 8192px 硬件纹理墙）
    const estMaxChartSide = Math.max((viewW || 380) * 1.9, (viewH || 760) * 1.9, 1200);
    const safeCap = Math.max(2.0, Math.floor((7680 / estMaxChartSide) * 100) / 100);

    if (tier === 'extreme') {
      // 按需启用极致超采样档：最高 4.25x 超采样，突破智能降分辨率限制
      return Math.min(Math.max(raw, 4.25), safeCap);
    }
    if (tier === 'ultra') {
      // 默认 3.0x 超清档：即使系统开启智能分辨率将 devicePixelRatio 压到 2.25，仍强制足额 3.0x 渲染
      return Math.min(Math.max(3.0, Math.min(raw, 3.5)), safeCap);
    }
    // 高刷省电档：2.0x
    return Math.min(Math.max(raw, 1.75), 2.0);
  }

  releaseMapCanvases(map) {
    if (!map) return;
    map.forEach((entry) => {
      if (entry && entry.canvas) {
        PlanetariumCacheHub.releaseCanvas(entry.canvas);
      }
    });
    map.clear();
  }

  releaseAllGpuBuffers({ keepActiveChart = false } = {}) {
    if (keepActiveChart) {
      this.chartBitmaps.forEach((entry, id) => {
        if (id !== this.activeChartId) {
          if (entry && entry.canvas) PlanetariumCacheHub.releaseCanvas(entry.canvas);
          this.chartBitmaps.delete(id);
          this.chartBreathingMap.delete(id);
          this.chartStarLookup.delete(id);
        }
      });
    } else {
      this.releaseMapCanvases(this.chartBitmaps);
      this.chartBreathingMap.clear();
      this.chartStarLookup.clear();
      if (this.planetBitmap && this.planetBitmap.canvas) PlanetariumCacheHub.releaseCanvas(this.planetBitmap.canvas);
      if (this.moonBitmap && this.moonBitmap.canvas) PlanetariumCacheHub.releaseCanvas(this.moonBitmap.canvas);
      if (this.brightBreathingSprite && this.brightBreathingSprite.canvas) PlanetariumCacheHub.releaseCanvas(this.brightBreathingSprite.canvas);
      if (this.meteorHeadSprite && this.meteorHeadSprite.canvas) PlanetariumCacheHub.releaseCanvas(this.meteorHeadSprite.canvas);
      this.planetBitmap = null;
      this.moonBitmap = null;
      this.brightBreathingSprite = null;
      this.meteorHeadSprite = null;
    }

    // 精灵图集与模糊纹理均可 <4ms 按需瞬时重烘焙，挂起/清缓存时立即归零 width/height 回收显存
    this.releaseMapCanvases(this.frostedSkyBitmaps);
    this.releaseMapCanvases(this.starSpriteCache);
    this.releaseMapCanvases(this.starLabelCache);
  }

  initScene(onBuffersResize, forceRebuild = false) {
    const rect = this.skyStage.getBoundingClientRect();
    this.cachedStageLeft = rect.left;
    this.cachedStageTop = rect.top;
    const newCw = Math.max(260, Math.round(rect.width));
    const newCh = Math.max(420, Math.round(rect.height));
    const newDpr = this.resolveTargetDpr(newCw, newCh);

    if (!forceRebuild && newCw === this.cw && newCh === this.ch && newDpr === this.dpr && this.chartBitmaps.size > 0) {
      if (onBuffersResize) onBuffersResize(this.dpr);
      return;
    }

    // 先显式归零旧 DPR 离屏画布尺寸，防止 Chromium Skia 纹理在 V8 GC 前驻留堆积
    this.releaseAllGpuBuffers({ keepActiveChart: false });

    this.cw = newCw;
    this.ch = newCh;
    this.dpr = newDpr;

    this.canvas.width = Math.round(this.cw * this.dpr);
    this.canvas.height = Math.round(this.ch * this.dpr);
    this.ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);

    if (onBuffersResize) onBuffersResize(this.dpr);

    this.planetBitmap = this.buildPlanetBitmap(this.cw, this.dpr);
    this.moonBitmap = this.buildMoonBitmap(this.cw, this.dpr);
    this.brightBreathingSprite = this.buildBrightBreathingSprite(this.dpr);
    this.meteorHeadSprite = this.buildMeteorHeadSprite(this.dpr);
    this.ensureChartBitmap(this.activeChartId);

    if (this.meteors.length === 0) {
      this.meteors = [
        this.createMeteor({ x: this.cw * 0.82, y: this.ch * 0.08, vx: -4.2, vy: 2.2, len: 118, alpha: 0.95, delay: 180 })
      ];
    }
  }

  ensureChartBitmap(chartId) {
    if (this.chartBitmaps.has(chartId)) return this.chartBitmaps.get(chartId);
    const chart = this.lib.getChart(chartId);
    if (!chart || this.cw <= 0 || this.ch <= 0) return null;

    // 严格 LRU=1 星图显存上限：构建新星图前先归零并淘汰非活跃星图离屏纹理（单张 3.0x 约 ~20MB）
    this.chartBitmaps.forEach((oldBmp, oldId) => {
      if (oldId !== chartId) {
        if (oldBmp && oldBmp.canvas) PlanetariumCacheHub.releaseCanvas(oldBmp.canvas);
        this.chartBitmaps.delete(oldId);
        this.chartBreathingMap.delete(oldId);
        this.chartStarLookup.delete(oldId);
      }
    });
    this.frostedSkyBitmaps.forEach((oldFrost, oldId) => {
      if (oldId !== chartId) {
        if (oldFrost && oldFrost.canvas) PlanetariumCacheHub.releaseCanvas(oldFrost.canvas);
        this.frostedSkyBitmaps.delete(oldId);
      }
    });

    const dims = this.getChartDimensions(chartId);
    const bmp = this.buildClusterGuidedSkyBitmap(dims.totalW, dims.totalH, this.dpr, chart);
    this.chartBitmaps.set(chartId, bmp);
    this.chartBreathingMap.set(chartId, this.buildClusterBreathingStars(chart, dims.totalW, dims.totalH));

    // 预构建零分配恒星查找索引表
    const byId = new Map();
    const list = (chart.stars || []).map((st) => {
      const node = { ref: st, sx: 0, sy: 0 };
      byId.set(st.id, node);
      return node;
    });
    const edgePairs = [];
    (chart.edges || []).forEach(([idA, idB]) => {
      const a = byId.get(idA);
      const b = byId.get(idB);
      if (a && b) edgePairs.push([a, b]);
    });
    this.chartStarLookup.set(chartId, { list, edgePairs });

    return bmp;
  }

  /**
   * 预烘焙毛玻璃深空高斯模糊缓存纹理（1/5 分辨率多级双线性降采样扩散 + 饱和度提亮）
   * 替代每帧吃满手机 GPU 的实时 CSS backdrop-filter: blur(16px)！
   */
  ensureFrostedSkyBitmap(chartId) {
    if (this.frostedSkyBitmaps.has(chartId)) return this.frostedSkyBitmaps.get(chartId);
    const baseBmp = this.ensureChartBitmap(chartId);
    if (!baseBmp) return null;

    const chart = this.lib.getChart(chartId) || this.getActiveChart();
    const scale1 = 0.28;
    const scale2 = 0.14;
    const w1 = Math.max(48, Math.round(baseBmp.width * scale1));
    const h1 = Math.max(72, Math.round(baseBmp.height * scale1));
    const w2 = Math.max(24, Math.round(baseBmp.width * scale2));
    const h2 = Math.max(36, Math.round(baseBmp.height * scale2));

    const pass1 = document.createElement('canvas');
    pass1.width = w1;
    pass1.height = h1;
    const ctx1 = pass1.getContext('2d');
    ctx1.imageSmoothingEnabled = true;

    ctx1.fillStyle = '#050812';
    ctx1.fillRect(0, 0, w1, h1);
    ctx1.drawImage(baseBmp.canvas, 0, 0, w1, h1);

    // 将主星点亮色也柔和融入预模糊底图，保证毛玻璃下方透出真实温暖星团光斑
    (chart.stars || []).forEach((st) => {
      if (st.unlocked === false || st.mag > 3) return;
      const pal = this.lib.getSpectral(st.spectral);
      const gx = st.rx * w1;
      const gy = st.ry * h1;
      const gr = Math.max(4, (4.5 - st.mag) * 4.2);
      const g = ctx1.createRadialGradient(gx, gy, 0, gx, gy, gr);
      g.addColorStop(0, `hsla(${pal.midHue}, ${Math.min(100, pal.midSat + 10)}%, 76%, 0.42)`);
      g.addColorStop(1, 'transparent');
      ctx1.fillStyle = g;
      ctx1.beginPath();
      ctx1.arc(gx, gy, gr, 0, Math.PI * 2);
      ctx1.fill();
    });

    if (chart.showPlanet && this.planetBitmap) {
      const px = this.cw * 1.03 * scale1;
      const py = this.ch * 0.49 * scale1;
      const pHalf = this.planetBitmap.halfSize * scale1;
      ctx1.drawImage(this.planetBitmap.canvas, px - pHalf, py - pHalf, pHalf * 2, pHalf * 2);
    }

    // 多级双线性金字塔模糊（100% 兼容包括旧版/定制 WebView 在内的全部设备，无需依赖慢速 ctx.filter）
    const pass2 = document.createElement('canvas');
    pass2.width = w2;
    pass2.height = h2;
    const ctx2 = pass2.getContext('2d');
    ctx2.imageSmoothingEnabled = true;
    ctx2.drawImage(pass1, 0, 0, w2, h2);

    ctx1.clearRect(0, 0, w1, h1);
    ctx1.globalAlpha = 1;
    ctx1.drawImage(pass2, 0, 0, w1, h1);
    // 轻微四向柔化卷积使光晕彻底丝滑无像素棱角
    ctx1.globalAlpha = 0.34;
    ctx1.drawImage(pass2, -1.2, 0, w1 + 2.4, h1);
    ctx1.drawImage(pass2, 0, -1.2, w1, h1 + 2.4);
    ctx1.globalAlpha = 1;
    PlanetariumCacheHub.releaseCanvas(pass2);

    const entry = { canvas: pass1, width: baseBmp.width, height: baseBmp.height };
    this.frostedSkyBitmaps.set(chartId, entry);
    return entry;
  }

  buildClusterBreathingStars(chart, totalW, totalH) {
    const rand = this.createSeededRandom(((chart.theme && chart.theme.seed) || 20250520) + 719);
    const gauss = () => {
      let u = 0;
      let v = 0;
      while (u === 0) u = rand();
      while (v === 0) v = rand();
      return Math.sqrt(-2.0 * Math.log(u)) * Math.cos(2.0 * Math.PI * v);
    };

    const groups = chart.stellarGroups || [];
    const mainStars = chart.stars || [];
    const isNearMainStar = (rx, ry) => mainStars.some(
      (ms) => Math.hypot((rx - ms.rx) * totalW, (ry - ms.ry) * totalH) < 18
    );

    const list = [];

    if (groups.length > 0) {
      groups.forEach((grp) => {
        const count = Math.max(8, Math.round((grp.starCount || 260) * 0.052));
        const cosA = Math.cos(grp.angle || 0);
        const sinA = Math.sin(grp.angle || 0);
        for (let i = 0; i < count; i++) {
          const u = gauss() * (grp.rxSpread || 0.12) * 0.82;
          const v = gauss() * (grp.rySpread || 0.055) * 0.82;
          const rx = grp.cx + u * cosA - v * sinA;
          const ry = grp.cy + u * sinA + v * cosA;
          if (rx < 0.02 || rx > 0.98 || ry < 0.05 || ry > 0.98) continue;
          if (isNearMainStar(rx, ry)) continue;

          const magRoll = rand();
          const isBright = magRoll < 0.14;
          const isMedium = magRoll >= 0.14 && magRoll < 0.48;
          list.push({
            rx,
            ry,
            r: isBright ? 1.25 + rand() * 0.45 : isMedium ? 0.82 + rand() * 0.36 : 0.45 + rand() * 0.32,
            baseAlpha: isBright ? 0.65 + rand() * 0.24 : isMedium ? 0.36 + rand() * 0.28 : 0.20 + rand() * 0.22,
            speed: 0.85 + rand() * 2.2,
            phase: rand() * Math.PI * 2,
            parallax: isBright ? 0.94 : isMedium ? 0.82 : 0.68,
            isBright
          });
        }
      });
    }

    const sparseAmbientCount = groups.length > 0 ? 24 : 90;
    for (let i = 0; i < sparseAmbientCount; i++) {
      const rx = rand();
      const ry = 0.03 + rand() * 0.95;
      if (isNearMainStar(rx, ry)) continue;
      list.push({
        rx,
        ry,
        r: 0.44 + rand() * 0.42,
        baseAlpha: 0.14 + rand() * 0.22,
        speed: 0.8 + rand() * 1.8,
        phase: rand() * Math.PI * 2,
        parallax: 0.66,
        isBright: false
      });
    }

    return list;
  }

  buildClusterGuidedSkyBitmap(totalWidth, totalHeight, pixelRatio, chart) {
    const offCanvas = document.createElement('canvas');
    offCanvas.width = Math.round(totalWidth * pixelRatio);
    offCanvas.height = Math.round(totalHeight * pixelRatio);
    const octx = offCanvas.getContext('2d');
    octx.scale(pixelRatio, pixelRatio);

    const rand = this.createSeededRandom((chart.theme && chart.theme.seed) || 20250520);
    const gauss = () => {
      let u = 0;
      let v = 0;
      while (u === 0) u = rand();
      while (v === 0) v = rand();
      return Math.sqrt(-2.0 * Math.log(u)) * Math.cos(2.0 * Math.PI * v);
    };

    const baseScale = Math.min(totalWidth, totalHeight) / 380;
    const groups = chart.stellarGroups || [];
    const mainStars = chart.stars || [];

    // 保护主星与二等星周围 16px 净空，防止随机背景星贴在主星边缘喧宾夺主
    const isNearMainStarPx = (sx, sy) => mainStars.some(
      (ms) => Math.hypot(sx - ms.rx * totalWidth, sy - ms.ry * totalHeight) < 16
    );

    // 1. 仅在各「星系群」内部渲染局部星云色彩组合
    octx.save();
    octx.globalCompositeOperation = 'screen';

    groups.forEach((grp) => {
      (grp.nebulae || []).forEach((n) => {
        const nx = (n.rx !== undefined ? n.rx : grp.cx + (n.dx || 0)) * totalWidth;
        const ny = (n.ry !== undefined ? n.ry : grp.cy + (n.dy || 0)) * totalHeight;

        const envR = n.rad * 1.25 * baseScale;
        const envGrad = octx.createRadialGradient(nx, ny, 0, nx, ny, envR);
        envGrad.addColorStop(0, `hsla(${n.hue}, ${n.sat}%, ${n.light}%, ${(n.alpha * 0.62).toFixed(3)})`);
        envGrad.addColorStop(0.52, `hsla(${n.hue + 8}, ${Math.max(22, n.sat - 10)}%, ${Math.max(14, n.light - 12)}%, ${(n.alpha * 0.24).toFixed(3)})`);
        envGrad.addColorStop(1, 'hsla(232, 60%, 6%, 0)');
        octx.fillStyle = envGrad;
        octx.beginPath();
        octx.arc(nx, ny, envR, 0, Math.PI * 2);
        octx.fill();

        for (let j = 0; j < 13; j++) {
          const ox = nx + gauss() * n.rad * 0.36 * baseScale;
          const oy = ny + gauss() * n.rad * 0.36 * baseScale;
          const kr = (13 + rand() * 32) * baseScale;
          const kg = octx.createRadialGradient(ox, oy, 0, ox, oy, kr);
          kg.addColorStop(0, `hsla(${n.hue}, ${n.sat}%, ${Math.min(82, n.light + 18)}%, ${(n.alpha * 0.46).toFixed(3)})`);
          kg.addColorStop(0.5, `hsla(${n.hue + 6}, ${Math.max(24, n.sat - 8)}%, ${n.light}%, ${(n.alpha * 0.20).toFixed(3)})`);
          kg.addColorStop(1, 'transparent');
          octx.fillStyle = kg;
          octx.beginPath();
          octx.arc(ox, oy, kr, 0, Math.PI * 2);
          octx.fill();
        }
      });
    });

    (chart.nebulae || []).forEach((n) => {
      const nx = n.rx * totalWidth;
      const ny = n.ry * totalHeight;
      for (let j = 0; j < 12; j++) {
        const ox = nx + gauss() * n.rad * 0.38;
        const oy = ny + gauss() * n.rad * 0.38;
        const kr = (12 + rand() * 30) * baseScale;
        const kg = octx.createRadialGradient(ox, oy, 0, ox, oy, kr);
        kg.addColorStop(0, `hsla(${n.hue}, ${n.sat}%, ${Math.min(82, n.light + 16)}%, ${(n.alpha * 0.48).toFixed(3)})`);
        kg.addColorStop(0.5, `hsla(${n.hue + 6}, ${Math.max(24, n.sat - 8)}%, ${n.light}%, ${(n.alpha * 0.22).toFixed(3)})`);
        kg.addColorStop(1, 'transparent');
        octx.fillStyle = kg;
        octx.beginPath();
        octx.arc(ox, oy, kr, 0, Math.PI * 2);
        octx.fill();
      }
    });
    octx.restore();

    // 2. 星群内部暗尘埃裂谷
    const riftStrength = (chart.theme && chart.theme.riftStrength) || 0.78;
    octx.save();
    octx.globalCompositeOperation = 'source-over';
    groups.forEach((grp) => {
      const spine = grp.riftSpine || [];
      if (spine.length < 2) return;
      for (let seg = 0; seg < spine.length - 1; seg++) {
        const a = spine[seg];
        const b = spine[seg + 1];
        for (let k = 0; k < 7; k++) {
          const t = k / 6;
          const rx = (a.rx + (b.rx - a.rx) * t) * totalWidth + gauss() * 5;
          const ry = (a.ry + (b.ry - a.ry) * t) * totalHeight + gauss() * 5;
          const darkR = ((a.r + (b.r - a.r) * t) + rand() * 10) * baseScale;

          const dg = octx.createRadialGradient(rx, ry, 0, rx, ry, darkR);
          dg.addColorStop(0, `hsla(236, 56%, 2.3%, ${(0.52 * riftStrength).toFixed(3)})`);
          dg.addColorStop(0.55, `hsla(246, 44%, 4.0%, ${(0.24 * riftStrength).toFixed(3)})`);
          dg.addColorStop(1, 'hsla(234, 50%, 3%, 0)');
          octx.fillStyle = dg;
          octx.beginPath();
          octx.arc(rx, ry, darkR, 0, Math.PI * 2);
          octx.fill();
        }
      }
    });
    octx.restore();

    // 3. Z 轴多尺度背景星绘制（严格控制背景星尺寸上限 <= 1.32px，确保一/二/三等主星具备压倒性主次层级）
    const drawDepthStar = (sx, sy, depthRoll, hue, sat) => {
      if (isNearMainStarPx(sx, sy)) return;
      let sr;
      let sa;
      if (depthRoll < 0.055) {
        sr = 1.02 + rand() * 0.32;
        sa = 0.70 + rand() * 0.22;
        const g = octx.createRadialGradient(sx, sy, 0, sx, sy, sr * 2.6);
        g.addColorStop(0, `hsla(${hue}, ${sat}%, 96%, ${sa.toFixed(3)})`);
        g.addColorStop(0.45, `hsla(${hue}, ${sat}%, 78%, ${(sa * 0.26).toFixed(3)})`);
        g.addColorStop(1, 'transparent');
        octx.fillStyle = g;
        octx.beginPath();
        octx.arc(sx, sy, sr * 2.6, 0, Math.PI * 2);
        octx.fill();
      } else if (depthRoll < 0.30) {
        sr = 0.68 + rand() * 0.36;
        sa = 0.42 + rand() * 0.32;
      } else {
        sr = 0.36 + rand() * 0.32;
        sa = 0.18 + rand() * 0.30;
      }

      octx.fillStyle = `hsla(${hue}, ${sat}%, 93%, ${sa.toFixed(3)})`;
      octx.beginPath();
      octx.arc(sx, sy, sr, 0, Math.PI * 2);
      octx.fill();
    };

    groups.forEach((grp) => {
      const cosA = Math.cos(grp.angle || 0);
      const sinA = Math.sin(grp.angle || 0);
      const count = grp.starCount || 300;
      const weights = grp.tintWeights || { champagne: 0.18, cyan: 0.34, rose: 0.08, cool: 0.40 };
      const c1 = weights.champagne;
      const c2 = c1 + weights.cyan;
      const c3 = c2 + weights.rose;

      for (let i = 0; i < count; i++) {
        const radialScale = 0.55 + 0.55 * Math.pow(rand(), 0.75);
        const u = gauss() * (grp.rxSpread || 0.13) * radialScale;
        const v = gauss() * (grp.rySpread || 0.055) * radialScale;
        const rx = grp.cx + u * cosA - v * sinA;
        const ry = grp.cy + u * sinA + v * cosA;
        if (rx < 0.01 || rx > 0.99 || ry < 0.055 || ry > 0.99) continue;

        if (grp.riftSpine && grp.riftSpine.length > 0) {
          let insideRift = false;
          for (let s = 0; s < grp.riftSpine.length; s++) {
            const sp = grp.riftSpine[s];
            const distPx = Math.hypot((rx - sp.rx) * totalWidth, (ry - sp.ry) * totalHeight);
            if (distPx < sp.r * 0.62 && rand() < 0.56) {
              insideRift = true;
              break;
            }
          }
          if (insideRift) continue;
        }

        const tintRoll = rand();
        let hue;
        let sat;
        if (tintRoll < c1) {
          hue = 38 + Math.round(rand() * 8);
          sat = 66;
        } else if (tintRoll < c2) {
          hue = 192 + Math.round(rand() * 14);
          sat = 78;
        } else if (tintRoll < c3) {
          hue = 336 + Math.round(rand() * 12);
          sat = 64;
        } else {
          hue = 212 + Math.round(rand() * 16);
          sat = 52;
        }

        drawDepthStar(rx * totalWidth, ry * totalHeight, rand(), hue, sat);
      }
    });

    // 4. 相邻星群之间的纤细银道过渡丝
    const streamLinks = [
      [0, 3], // Cygnus -> Aquila
      [3, 4], // Aquila -> Ophiuchus
      [4, 5], // Ophiuchus -> Cepheus
      [5, 6]  // Cepheus -> Cassiopeia
    ];
    streamLinks.forEach(([iA, iB]) => {
      const gA = groups[iA];
      const gB = groups[iB];
      if (!gA || !gB) return;
      for (let k = 0; k < 56; k++) {
        const t = rand();
        const rx = gA.cx + (gB.cx - gA.cx) * t + gauss() * 0.042;
        const ry = gA.cy + (gB.cy - gA.cy) * t + gauss() * 0.024;
        if (rx < 0.02 || rx > 0.98 || ry < 0.07 || ry > 0.98) continue;
        drawDepthStar(rx * totalWidth, ry * totalHeight, 0.16 + rand() * 0.84, 212 + Math.round(rand() * 14), 48);
      }
    });

    // 5. 非星群深空极稀疏微弱场星
    const sparseVoidCount = groups.length > 0 ? 115 : 420;
    for (let i = 0; i < sparseVoidCount; i++) {
      const sx = rand() * totalWidth;
      const sy = rand() * totalHeight;
      if (isNearMainStarPx(sx, sy)) continue;
      const sr = rand() < 0.12 ? 0.85 + rand() * 0.28 : 0.36 + rand() * 0.30;
      const sa = sy < totalHeight * 0.075 ? 0.12 + rand() * 0.18 : 0.16 + rand() * 0.26;
      octx.fillStyle = `hsla(214, 42%, 90%, ${sa.toFixed(3)})`;
      octx.beginPath();
      octx.arc(sx, sy, sr, 0, Math.PI * 2);
      octx.fill();
    }

    return { canvas: offCanvas, width: totalWidth, height: totalHeight };
  }

  buildPlanetBitmap(viewportW, pixelRatio) {
    const pr = Math.max(105, viewportW * 0.36);
    const pad = 38;
    const size = Math.ceil((pr + pad) * 2);
    const offCanvas = document.createElement('canvas');
    offCanvas.width = Math.round(size * pixelRatio);
    offCanvas.height = Math.round(size * pixelRatio);
    const pctx = offCanvas.getContext('2d');
    pctx.scale(pixelRatio, pixelRatio);

    const cx = size * 0.5;
    const cy = size * 0.5;
    const rand = this.createSeededRandom(908172);

    const atmoGrad = pctx.createRadialGradient(cx - pr * 0.08, cy - pr * 0.08, pr * 0.9, cx, cy, pr * 1.16);
    atmoGrad.addColorStop(0, 'hsla(198, 86%, 72%, 0.38)');
    atmoGrad.addColorStop(0.38, 'hsla(220, 74%, 48%, 0.15)');
    atmoGrad.addColorStop(1, 'hsla(232, 70%, 20%, 0)');
    pctx.fillStyle = atmoGrad;
    pctx.beginPath();
    pctx.arc(cx, cy, pr * 1.16, 0, Math.PI * 2);
    pctx.fill();

    pctx.save();
    pctx.beginPath();
    pctx.arc(cx, cy, pr, 0, Math.PI * 2);
    pctx.clip();

    const bodyGrad = pctx.createRadialGradient(
      cx - pr * 0.62, cy - pr * 0.48, pr * 0.04,
      cx + pr * 0.15, cy + pr * 0.15, pr * 1.15
    );
    bodyGrad.addColorStop(0, 'hsl(216, 48%, 24%)');
    bodyGrad.addColorStop(0.28, 'hsl(222, 50%, 13%)');
    bodyGrad.addColorStop(0.64, 'hsl(228, 56%, 6.2%)');
    bodyGrad.addColorStop(1, 'hsl(234, 62%, 2.8%)');
    pctx.fillStyle = bodyGrad;
    pctx.fillRect(cx - pr, cy - pr, pr * 2, pr * 2);

    for (let i = 0; i < 180; i++) {
      const angle = rand() * Math.PI * 2;
      const dist = Math.sqrt(rand()) * pr * 0.96;
      const bx = cx + Math.cos(angle) * dist;
      const by = cy + Math.sin(angle) * dist;
      const rx = 4 + rand() * 24;
      const ry = 2 + rand() * 10;
      const rot = -0.45 + (rand() - 0.5) * 0.35;
      const lightFactor = Math.max(0, 1 - Math.hypot(bx - (cx - pr * 0.55), by - (cy - pr * 0.45)) / (pr * 1.15));
      pctx.fillStyle = rand() > 0.45
        ? `hsla(208, 65%, 66%, ${(0.024 + rand() * 0.055) * (0.3 + lightFactor)})`
        : `hsla(232, 75%, 3%, ${0.06 + rand() * 0.14})`;
      pctx.beginPath();
      pctx.ellipse(bx, by, rx, ry, rot, 0, Math.PI * 2);
      pctx.fill();
    }
    pctx.restore();

    pctx.save();
    pctx.strokeStyle = 'hsla(194, 92%, 88%, 0.85)';
    pctx.lineWidth = 1.75;
    pctx.shadowColor = 'hsla(196, 90%, 76%, 0.85)';
    pctx.shadowBlur = 12;
    pctx.beginPath();
    pctx.arc(cx, cy, pr - 0.5, Math.PI * 0.86, Math.PI * 1.62);
    pctx.stroke();
    pctx.restore();

    return { canvas: offCanvas, radius: pr, halfSize: size * 0.5 };
  }

  buildMoonBitmap(viewportW, pixelRatio) {
    const mr = Math.max(12, viewportW * 0.036);
    const pad = 4;
    const size = Math.ceil((mr + pad) * 2);
    const c = document.createElement('canvas');
    c.width = Math.round(size * pixelRatio);
    c.height = Math.round(size * pixelRatio);
    const mctx = c.getContext('2d');
    mctx.scale(pixelRatio, pixelRatio);
    const cx = size * 0.5;
    const cy = size * 0.5;
    const moonGrad = mctx.createRadialGradient(cx - mr * 0.38, cy - mr * 0.35, mr * 0.08, cx, cy, mr);
    moonGrad.addColorStop(0, 'hsl(216, 38%, 32%)');
    moonGrad.addColorStop(0.48, 'hsl(224, 46%, 12%)');
    moonGrad.addColorStop(1, 'hsl(232, 58%, 3.5%)');
    mctx.fillStyle = moonGrad;
    mctx.beginPath();
    mctx.arc(cx, cy, mr, 0, Math.PI * 2);
    mctx.fill();

    mctx.strokeStyle = 'hsla(196, 82%, 82%, 0.55)';
    mctx.lineWidth = 1.0;
    mctx.beginPath();
    mctx.arc(cx, cy, mr - 0.4, Math.PI * 0.72, Math.PI * 1.56);
    mctx.stroke();

    return { canvas: c, halfSize: size * 0.5 };
  }

  buildBrightBreathingSprite(pixelRatio) {
    const size = 28;
    const c = document.createElement('canvas');
    c.width = Math.round(size * pixelRatio);
    c.height = Math.round(size * pixelRatio);
    const gctx = c.getContext('2d');
    gctx.scale(pixelRatio, pixelRatio);
    const half = size * 0.5;
    const sg = gctx.createRadialGradient(half, half, 0, half, half, half);
    sg.addColorStop(0, 'hsla(210, 28%, 99%, 0.84)');
    sg.addColorStop(0.42, 'hsla(212, 32%, 86%, 0.24)');
    sg.addColorStop(1, 'transparent');
    gctx.fillStyle = sg;
    gctx.beginPath();
    gctx.arc(half, half, half, 0, Math.PI * 2);
    gctx.fill();
    return { canvas: c, half };
  }

  buildMeteorHeadSprite(pixelRatio) {
    const size = 28;
    const c = document.createElement('canvas');
    c.width = Math.round(size * pixelRatio);
    c.height = Math.round(size * pixelRatio);
    const hctx = c.getContext('2d');
    hctx.scale(pixelRatio, pixelRatio);
    const half = size * 0.5;
    const hg = hctx.createRadialGradient(half, half, 0, half, half, half);
    hg.addColorStop(0, 'hsla(196, 100%, 98%, 1)');
    hg.addColorStop(0.4, 'hsla(204, 95%, 82%, 0.52)');
    hg.addColorStop(1, 'transparent');
    hctx.fillStyle = hg;
    hctx.beginPath();
    hctx.arc(half, half, half, 0, Math.PI * 2);
    hctx.fill();
    return { canvas: c, half };
  }

  /**
   * 恒星与十字/对角星芒离屏 Sprite 图集缓存（100% 保留原版 Google Drive 渲染结构，运行时单次 drawImage 贴图）
   */
  ensureStarSprite(mag = 2, spectral = 'rigel', unlocked = true) {
    const clampedMag = Math.max(0, Math.min(6, Math.round(Number.isFinite(Number(mag)) ? Number(mag) : 2)));
    const palette = this.lib.getSpectral(spectral);
    const key = `${clampedMag}|${palette.key}|${unlocked ? 1 : 0}`;
    if (this.starSpriteCache.has(key)) return this.starSpriteCache.get(key);

    const profile = this.lib.getMagnitudeProfile(clampedMag);
    const r = profile.radius * (unlocked ? 1 : 0.78);
    const outerHaloR = r * profile.haloMult;
    const maxExtent = Math.ceil(Math.max(outerHaloR, profile.rayMult > 0 && unlocked ? r * profile.rayMult : 0) + 3);
    const size = maxExtent * 2;

    const c = document.createElement('canvas');
    c.width = Math.round(size * this.dpr);
    c.height = Math.round(size * this.dpr);
    const sctx = c.getContext('2d');
    sctx.scale(this.dpr, this.dpr);

    this.drawStarNodeDirect(sctx, maxExtent, maxExtent, {
      mag: clampedMag,
      spectral: palette.key,
      boost: 0,
      breatheOffset: 0,
      unlocked,
      isHighlighted: false
    });

    const sprite = { canvas: c, halfSize: maxExtent, baseRadius: r };
    this.starSpriteCache.set(key, sprite);
    return sprite;
  }

  /**
   * 恒星文字与赤经/赤纬标签离屏缓存（消除每帧 15+ 次 shadowBlur=4 + fillText 引起的移动端 Skia 卡顿）
   */
  ensureStarLabelSprite(st, isHighlighted = false) {
    const key = `${st.id}|${st.unlocked !== false ? 1 : 0}|${isHighlighted ? 1 : 0}`;
    if (this.starLabelCache.has(key)) return this.starLabelCache.get(key);

    const profile = this.lib.getMagnitudeProfile(st.mag);
    const palette = this.lib.getSpectral(st.spectral);
    const pad = 8;
    const w = 144;
    const h = 44;

    const c = document.createElement('canvas');
    c.width = Math.round(w * this.dpr);
    c.height = Math.round(h * this.dpr);
    const lctx = c.getContext('2d');
    lctx.scale(this.dpr, this.dpr);

    lctx.globalAlpha = st.unlocked !== false ? 1 : 0.45;
    lctx.font = profile.labelFont;
    lctx.fillStyle = palette.labelColor;
    lctx.shadowColor = 'hsla(232, 90%, 3%, 0.92)';
    lctx.shadowBlur = 4;
    lctx.fillText(st.name || '', pad, 15);

    lctx.font = '400 8px "JetBrains Mono", Consolas, monospace';
    lctx.fillStyle = 'hsla(214, 42%, 76%, 0.64)';
    if (st.ra) lctx.fillText(st.ra, pad, 27);
    if (st.dec) lctx.fillText(st.dec, pad, 37);

    const labelSprite = { canvas: c, w, h, ox: pad, oy: 15 };
    this.starLabelCache.set(key, labelSprite);
    return labelSprite;
  }

  createMeteor(custom = {}) {
    const fromRight = custom.vx !== undefined ? custom.vx < 0 : Math.random() > 0.3;
    return {
      x: custom.x ?? (fromRight ? this.cw * (0.58 + Math.random() * 0.36) : this.cw * (0.08 + Math.random() * 0.25)),
      y: custom.y ?? this.ch * (0.04 + Math.random() * 0.32),
      vx: custom.vx ?? (fromRight ? -(4.2 + Math.random() * 2.2) : (3.4 + Math.random() * 1.8)),
      vy: custom.vy ?? (1.6 + Math.random() * 1.3),
      len: custom.len ?? (85 + Math.random() * 55),
      alpha: custom.alpha ?? 0.94,
      life: 0,
      maxLife: custom.maxLife ?? (82 + Math.random() * 36),
      delay: custom.delay ?? 0,
      isSpecial: custom.isSpecial || false
    };
  }

  /**
   * 原版 Google Drive 恒星光晕 + 十字/对角星芒精确绘制（用于烘焙 Sprite 图集及悬停高亮态）
   */
  drawStarNodeDirect(targetCtx, x, y, { mag = 2, spectral = 'rigel', boost = 0, breatheOffset = 0, unlocked = true, isHighlighted = false } = {}) {
    const profile = this.lib.getMagnitudeProfile(mag);
    const palette = this.lib.getSpectral(spectral);
    const dimFactor = unlocked ? 1.0 : 0.34;
    const r = (profile.radius + breatheOffset + boost * 1.35 + (isHighlighted ? 0.65 : 0)) * (unlocked ? 1 : 0.78);
    const outerHaloR = r * (profile.haloMult + boost * 2.4 + (isHighlighted ? 1.4 : 0));

    targetCtx.save();
    targetCtx.globalAlpha = dimFactor;
    targetCtx.globalCompositeOperation = 'lighter';

    const haloGrad = targetCtx.createRadialGradient(x, y, 0, x, y, outerHaloR);
    haloGrad.addColorStop(0, palette.core);
    haloGrad.addColorStop(0.16, palette.inner);
    haloGrad.addColorStop(0.38, `hsla(${palette.midHue}, ${palette.midSat}%, ${palette.midLight}%, ${(0.36 + boost * 0.22).toFixed(3)})`);
    haloGrad.addColorStop(0.68, `hsla(${palette.outerHue}, 76%, 52%, ${(0.12 + boost * 0.10).toFixed(3)})`);
    haloGrad.addColorStop(1, `hsla(${palette.outerHue}, 72%, 34%, 0)`);
    targetCtx.fillStyle = haloGrad;
    targetCtx.beginPath();
    targetCtx.arc(x, y, outerHaloR, 0, Math.PI * 2);
    targetCtx.fill();

    if (profile.rayMult > 0 && unlocked) {
      const rayLen = r * (profile.rayMult + boost * 2.0);
      const angles = profile.diagRays ? [0, Math.PI * 0.5, Math.PI * 0.25, Math.PI * 0.75] : [0, Math.PI * 0.5];
      angles.forEach((ang, idx) => {
        const isDiag = idx >= 2;
        const len = isDiag ? rayLen * 0.56 : rayLen;
        const cos = Math.cos(ang);
        const sin = Math.sin(ang);
        const rayGrad = targetCtx.createLinearGradient(x - cos * len, y - sin * len, x + cos * len, y + sin * len);
        const peakAlpha = isDiag ? (0.28 + boost * 0.22) : (0.56 + boost * 0.30);
        rayGrad.addColorStop(0, `${palette.rayPrefix}0)`);
        rayGrad.addColorStop(0.5, `${palette.rayPrefix}${peakAlpha.toFixed(3)})`);
        rayGrad.addColorStop(1, `${palette.rayPrefix}0)`);
        targetCtx.strokeStyle = rayGrad;
        targetCtx.lineWidth = isDiag ? 0.85 : 1.15;
        targetCtx.beginPath();
        targetCtx.moveTo(x - cos * len, y - sin * len);
        targetCtx.lineTo(x + cos * len, y + sin * len);
        targetCtx.stroke();
      });
    }

    targetCtx.fillStyle = unlocked ? '#ffffff' : 'hsla(214, 30%, 72%, 0.75)';
    targetCtx.beginPath();
    targetCtx.arc(x, y, r * 0.76, 0, Math.PI * 2);
    targetCtx.fill();
    targetCtx.restore();
  }

  /**
   * 统一基于视星等 (mag) 与光谱色库 (spectral) 绘制星体节点
   * 常规帧直接走 GPU Sprite 贴图缓存（0 次渐变分配），仅指针贴近悬停/高亮的那 1~2 颗星走动态增强。
   */
  drawStarNode(targetCtx, x, y, { mag = 2, spectral = 'rigel', boost = 0, now = 0, unlocked = true, isHighlighted = false } = {}) {
    const breathe = Math.sin(now * 0.0028 + x * 0.05) * (isHighlighted ? 0.42 : 0.24);
    // 3.0x 默认档与 4.25x 极致档直接矢量绘制主星光晕与十字/对角星芒，彻底消除贴图二次缩放模糊
    if (this.dpr >= 2.9 || boost > 0.04 || isHighlighted) {
      this.drawStarNodeDirect(targetCtx, x, y, { mag, spectral, boost, breatheOffset: breathe, unlocked, isHighlighted });
      return;
    }

    const sprite = this.ensureStarSprite(mag, spectral, unlocked);
    const scale = Math.max(0.86, Math.min(1.14, 1 + breathe / Math.max(1.2, sprite.baseRadius * 1.4)));
    const half = sprite.halfSize * scale;
    targetCtx.save();
    targetCtx.globalCompositeOperation = 'lighter';
    targetCtx.drawImage(sprite.canvas, x - half, y - half, half * 2, half * 2);
    targetCtx.restore();
  }

  renderSceneToContext(targetCtx, viewW, viewH, now, options = {}) {
    const isLens = Boolean(options.isLens);
    const chartId = options.chartId || this.activeChartId;
    const chart = this.lib.getChart(chartId) || this.getActiveChart();
    const dims = this.getChartDimensions(chartId);
    const scrollX = options.overrideScrollX !== undefined ? options.overrideScrollX : this.currentScrollX;
    const scrollY = options.overrideScrollY !== undefined ? options.overrideScrollY : this.currentScrollY;
    const renderPlanet = options.renderPlanet !== undefined ? options.renderPlanet : chart.showPlanet;

    targetCtx.clearRect(0, 0, viewW, viewH);

    const bmp = this.ensureChartBitmap(chartId);
    if (bmp) {
      const snapDpr = this.dpr || 3;
      const drawX = Math.round(-scrollX * 0.86 * snapDpr) / snapDpr;
      const drawY = Math.round(-scrollY * 0.86 * snapDpr) / snapDpr;
      targetCtx.drawImage(
        bmp.canvas,
        drawX,
        drawY,
        bmp.width,
        bmp.height
      );
    }

    const breathingStars = this.chartBreathingMap.get(chartId) || [];
    const hoverRadius = 78;
    const hasHover = !isLens && this.pointerPos.active;
    const pxHover = this.pointerPos.x;
    const pyHover = this.pointerPos.y;

    for (let i = 0, len = breathingStars.length; i < len; i++) {
      const s = breathingStars[i];
      const sx = s.rx * dims.totalW - scrollX * s.parallax;
      const sy = s.ry * dims.totalH - scrollY * s.parallax;
      if (sx < -20 || sx > viewW + 20 || sy < -20 || sy > viewH + 20) continue;

      const wave = Math.sin(now * 0.0022 * s.speed + s.phase) * 0.18 +
                   Math.cos(now * 0.0011 * s.speed - s.phase) * 0.09;
      let alpha = Math.max(0.08, Math.min(1, s.baseAlpha + wave));
      let radius = s.r;
      let proximityBoost = 0;

      if (hasHover) {
        const dx = sx - pxHover;
        const dy = sy - pyHover;
        if (Math.abs(dx) < hoverRadius && Math.abs(dy) < hoverRadius) {
          const dist = Math.hypot(dx, dy);
          if (dist < hoverRadius) {
            proximityBoost = Math.pow(1 - dist / hoverRadius, 1.5);
            alpha = Math.min(1, alpha + proximityBoost * 0.52);
            radius = s.r * (1 + proximityBoost * 0.72);
          }
        }
      }

      if ((proximityBoost > 0.12 || s.isBright) && this.brightBreathingSprite) {
        const glowR = radius * (3.0 + proximityBoost * 2.0);
        targetCtx.globalAlpha = alpha;
        targetCtx.drawImage(
          this.brightBreathingSprite.canvas,
          sx - glowR,
          sy - glowR,
          glowR * 2,
          glowR * 2
        );
      }

      targetCtx.globalAlpha = alpha;
      targetCtx.fillStyle = '#f7faff';
      targetCtx.beginPath();
      targetCtx.arc(sx, sy, radius, 0, Math.PI * 2);
      targetCtx.fill();
    }
    targetCtx.globalAlpha = 1;

    const minors = chart.minorConstellations || [];
    for (let g = 0; g < minors.length; g++) {
      const group = minors[g];
      targetCtx.save();
      targetCtx.strokeStyle = 'hsla(214, 58%, 76%, 0.20)';
      targetCtx.lineWidth = 0.85;
      targetCtx.setLineDash([2.2, 3.2]);
      targetCtx.beginPath();
      for (let l = 0; l < group.lines.length; l++) {
        const [i0, i1] = group.lines[l];
        const p0 = group.points[i0];
        const p1 = group.points[i1];
        targetCtx.moveTo(p0.rx * dims.totalW - scrollX * 0.9, p0.ry * dims.totalH - scrollY * 0.9);
        targetCtx.lineTo(p1.rx * dims.totalW - scrollX * 0.9, p1.ry * dims.totalH - scrollY * 0.9);
      }
      targetCtx.stroke();
      targetCtx.restore();

      for (let p = 0; p < group.points.length; p++) {
        const pt = group.points[p];
        const px = pt.rx * dims.totalW - scrollX * 0.9;
        const py = pt.ry * dims.totalH - scrollY * 0.9;
        if (px < -20 || px > viewW + 20 || py < -20 || py > viewH + 20) continue;
        if (pt.bright) {
          this.drawStarNode(targetCtx, px, py, { mag: 4, spectral: 'frost', now });
        } else {
          targetCtx.fillStyle = 'hsla(210, 42%, 94%, 0.80)';
          targetCtx.beginPath();
          targetCtx.arc(px, py, pt.r * 0.78, 0, Math.PI * 2);
          targetCtx.fill();
        }
      }
    }

    const lookup = this.chartStarLookup.get(chartId);
    const starNodes = lookup ? lookup.list : [];
    const edgePairs = lookup ? lookup.edgePairs : [];

    for (let i = 0; i < starNodes.length; i++) {
      const node = starNodes[i];
      const st = node.ref;
      node.sx = st.rx * dims.totalW - scrollX;
      node.sy = st.ry * dims.totalH - scrollY;
      if (!isLens) {
        let targetHover = 0;
        if (hasHover) {
          const dx = node.sx - pxHover;
          const dy = node.sy - pyHover;
          if (Math.abs(dx) < 92 && Math.abs(dy) < 92) {
            const dist = Math.hypot(dx, dy);
            if (dist < 92) targetHover = Math.pow(1 - dist / 92, 1.4);
          }
        }
        st.hoverLevel += (targetHover - st.hoverLevel) * 0.16;
      }
    }

    targetCtx.save();
    targetCtx.strokeStyle = isLens ? 'hsla(194, 82%, 86%, 0.52)' : 'hsla(210, 68%, 82%, 0.32)';
    targetCtx.lineWidth = 0.95;
    targetCtx.setLineDash([3, 3.8]);
    targetCtx.beginPath();
    for (let e = 0; e < edgePairs.length; e++) {
      const [a, b] = edgePairs[e];
      targetCtx.moveTo(a.sx, a.sy);
      targetCtx.lineTo(b.sx, b.sy);
    }
    targetCtx.stroke();
    targetCtx.restore();

    for (let i = 0; i < starNodes.length; i++) {
      const node = starNodes[i];
      const st = node.ref;
      if (node.sx < -60 || node.sx > viewW + 60 || node.sy < -40 || node.sy > viewH + 40) continue;
      const isHighlighted = Boolean(options.highlightStarId && options.highlightStarId === st.id);
      this.drawStarNode(targetCtx, node.sx, node.sy, {
        mag: st.mag,
        spectral: st.spectral,
        boost: st.hoverLevel,
        now,
        unlocked: st.unlocked !== false,
        isHighlighted
      });

      const profile = this.lib.getMagnitudeProfile(st.mag);
      if (!profile.showLabel && !isHighlighted) continue;

      const lx = node.sx + (st.labelOffset ? st.labelOffset.x : 15);
      const ly = node.sy + (st.labelOffset ? st.labelOffset.y : -6);
      if (this.dpr >= 2.9) {
        // 3.0x / 4.25x 档位直接矢量绘制星名与赤经赤纬微缩字体，彻底杜绝亚像素贴图边缘发虚
        const palette = this.lib.getSpectral(st.spectral);
        targetCtx.save();
        targetCtx.globalAlpha = st.unlocked !== false ? 1 : 0.45;
        targetCtx.font = profile.labelFont;
        targetCtx.fillStyle = palette.labelColor;
        targetCtx.shadowColor = 'hsla(232, 90%, 3%, 0.92)';
        targetCtx.shadowBlur = 3.5;
        targetCtx.fillText(st.name || '', lx, ly);
        targetCtx.shadowBlur = 0;
        targetCtx.font = '400 8px "JetBrains Mono", Consolas, monospace';
        targetCtx.fillStyle = 'hsla(214, 42%, 76%, 0.68)';
        if (st.ra) targetCtx.fillText(st.ra, lx, ly + 12);
        if (st.dec) targetCtx.fillText(st.dec, lx, ly + 22);
        targetCtx.restore();
      } else {
        const labelSprite = this.ensureStarLabelSprite(st, isHighlighted);
        targetCtx.drawImage(labelSprite.canvas, lx - labelSprite.ox, ly - labelSprite.oy, labelSprite.w, labelSprite.h);
      }
    }

    for (let p = 0; p < this.pulseWaves.length; p++) {
      const pw = this.pulseWaves[p];
      const easeOut = 1 - Math.pow(1 - pw.progress, 3);
      const alpha = (1 - pw.progress) * 0.62;
      for (let i = 0; i < starNodes.length; i++) {
        const node = starNodes[i];
        const st = node.ref;
        if (st.mag > 1 || st.unlocked === false) continue;
        if (node.sx < -30 || node.sx > viewW + 30 || node.sy < -30 || node.sy > viewH + 30) continue;
        const palette = this.lib.getSpectral(st.spectral);
        targetCtx.save();
        targetCtx.strokeStyle = `hsla(${palette.midHue}, 90%, 90%, ${alpha.toFixed(3)})`;
        targetCtx.lineWidth = 1.25;
        targetCtx.beginPath();
        targetCtx.arc(node.sx, node.sy, 5 + easeOut * 42, 0, Math.PI * 2);
        targetCtx.stroke();
        targetCtx.restore();
      }
    }

    for (let i = 0; i < this.meteors.length; i++) {
      const m = this.meteors[i];
      if (m.delay > 0) continue;
      const lifeRatio = m.life / m.maxLife;
      const fade = lifeRatio < 0.15
        ? lifeRatio / 0.15
        : lifeRatio > 0.75
          ? Math.max(0, (1 - lifeRatio) / 0.25)
          : 1;
      const curAlpha = m.alpha * fade;
      const speed = Math.hypot(m.vx, m.vy);
      const ux = m.vx / speed;
      const uy = m.vy / speed;
      const headX = m.x - scrollX * 0.25;
      const headY = m.y - scrollY * 0.35;
      const tailX = headX - ux * m.len;
      const tailY = headY - uy * m.len;

      const tailGrad = targetCtx.createLinearGradient(headX, headY, tailX, tailY);
      tailGrad.addColorStop(0, `hsla(196, 100%, 98%, ${curAlpha})`);
      tailGrad.addColorStop(0.22, `hsla(204, 92%, 84%, ${curAlpha * 0.70})`);
      tailGrad.addColorStop(0.6, `hsla(218, 82%, 64%, ${curAlpha * 0.26})`);
      tailGrad.addColorStop(1, 'hsla(226, 80%, 48%, 0)');

      targetCtx.save();
      targetCtx.globalCompositeOperation = 'lighter';
      targetCtx.strokeStyle = tailGrad;
      targetCtx.lineWidth = m.isSpecial ? 2.0 : 1.45;
      targetCtx.lineCap = 'round';
      targetCtx.beginPath();
      targetCtx.moveTo(headX, headY);
      targetCtx.lineTo(tailX, tailY);
      targetCtx.stroke();

      if (this.meteorHeadSprite) {
        const hr = m.isSpecial ? 12 : 8.5;
        targetCtx.globalAlpha = curAlpha;
        targetCtx.drawImage(this.meteorHeadSprite.canvas, headX - hr, headY - hr, hr * 2, hr * 2);
      }
      targetCtx.restore();
    }

    if (renderPlanet && this.planetBitmap) {
      const pr = this.planetBitmap.radius;
      const px = this.cw * 1.03 - scrollX * 0.16;
      const py = this.ch * 0.49 - scrollY * 0.22;

      if (this.moonBitmap) {
        const mx = px - pr * 0.90;
        const my = py - pr * 0.44;
        targetCtx.drawImage(
          this.moonBitmap.canvas,
          mx - this.moonBitmap.halfSize,
          my - this.moonBitmap.halfSize,
          this.moonBitmap.halfSize * 2,
          this.moonBitmap.halfSize * 2
        );
      }

      targetCtx.drawImage(
        this.planetBitmap.canvas,
        px - this.planetBitmap.halfSize,
        py - this.planetBitmap.halfSize,
        this.planetBitmap.halfSize * 2,
        this.planetBitmap.halfSize * 2
      );
    }
  }

  bindEvents() {
    this.skyStage.addEventListener('pointerdown', (e) => {
      this.isDraggingScroll = true;
      this.skyStage.classList.add('dragging');
      this.dragStartX = e.clientX;
      this.dragStartY = e.clientY;
      this.lastPointerX = e.clientX;
      this.lastPointerY = e.clientY;
      this.dragBaseX = this.targetScrollX;
      this.dragBaseY = this.targetScrollY;
      this.scrollVelocityX = 0;
      this.scrollVelocityY = 0;

      const rect = this.skyStage.getBoundingClientRect();
      this.cachedStageLeft = rect.left;
      this.cachedStageTop = rect.top;
      this.pointerPos.x = e.clientX - this.cachedStageLeft;
      this.pointerPos.y = e.clientY - this.cachedStageTop;
      this.pointerPos.active = true;
      this.skyStage.setPointerCapture(e.pointerId);
    });

    this.skyStage.addEventListener('pointermove', (e) => {
      this.pointerPos.x = e.clientX - this.cachedStageLeft;
      this.pointerPos.y = e.clientY - this.cachedStageTop;
      this.pointerPos.active = true;

      if (!this.isDraggingScroll) return;
      const deltaX = this.dragStartX - e.clientX;
      const deltaY = this.dragStartY - e.clientY;
      this.scrollVelocityX = this.lastPointerX - e.clientX;
      this.scrollVelocityY = this.lastPointerY - e.clientY;
      this.lastPointerX = e.clientX;
      this.lastPointerY = e.clientY;
      this.setDampedTargetScroll(this.dragBaseX + deltaX, this.dragBaseY + deltaY);
    });

    const endDrag = (e) => {
      if (!this.isDraggingScroll) return;
      this.isDraggingScroll = false;
      this.skyStage.classList.remove('dragging');
      this.pointerPos.active = false;
      if (e && this.skyStage.hasPointerCapture(e.pointerId)) {
        this.skyStage.releasePointerCapture(e.pointerId);
      }
      this.applyMomentumScroll(this.scrollVelocityX * 3.2, this.scrollVelocityY * 3.2);
    };

    this.skyStage.addEventListener('pointerup', endDrag);
    this.skyStage.addEventListener('pointercancel', endDrag);

    this.skyStage.addEventListener('pointerleave', () => {
      if (!this.isDraggingScroll) {
        this.pointerPos.active = false;
      }
    });
  }

  hasActiveMotion() {
    if (this.isDraggingScroll || this.pointerPos.active || this.pulseWaves.length > 0) return true;
    if (Math.abs(this.targetScrollX - this.currentScrollX) > 0.18 || Math.abs(this.targetScrollY - this.currentScrollY) > 0.18) {
      return true;
    }
    for (let i = 0; i < this.meteors.length; i++) {
      if (this.meteors[i].delay <= 0) return true;
    }
    return false;
  }

  update(dt, isObservationScrolling = false) {
    const safeDt = Math.min(0.05, Math.max(0.001, dt || 0.01667));
    const activelyScrolling = this.isDraggingScroll || isObservationScrolling;
    // 基于 dt 的连续时间指数弹簧阻尼：60Hz / 90Hz / 120Hz 全刷率手感完全一致，零掉帧突跳
    const rate = activelyScrolling ? 14.8 : 5.6;
    const spring = 1 - Math.exp(-rate * safeDt);
    this.currentScrollX += (this.targetScrollX - this.currentScrollX) * spring;
    this.currentScrollY += (this.targetScrollY - this.currentScrollY) * spring;

    const dims = this.getChartDimensions(this.activeChartId);
    if (this.axisModeEl && this.declinationEl) {
      let nextAxis = '';
      let nextDec = '';
      if (dims.axis === 'horizontal') {
        const raHrs = (18.0 + (this.currentScrollX / Math.max(1, dims.maxScrollX)) * 4.5).toFixed(1);
        nextAxis = 'HORIZONTAL SCROLL';
        nextDec = `RA ${raHrs}h`;
      } else if (dims.axis === 'both') {
        const raHrs = (18.0 + (this.currentScrollX / Math.max(1, dims.maxScrollX)) * 4.5).toFixed(1);
        const decDeg = (45.3 - (this.currentScrollY / Math.max(1, dims.maxScrollY)) * 38.5).toFixed(1);
        nextAxis = 'FREE PAN';
        nextDec = `RA ${raHrs}h · DEC ${decDeg >= 0 ? '+' : ''}${decDeg}°`;
      } else {
        const decDeg = (45.3 - (this.currentScrollY / Math.max(1, dims.maxScrollY)) * 38.5).toFixed(1);
        nextAxis = 'VERTICAL SCROLL';
        nextDec = `DEC ${decDeg >= 0 ? '+' : ''}${decDeg}°`;
      }

      if (nextAxis !== this.lastAxisLabelText) {
        this.lastAxisLabelText = nextAxis;
        this.axisModeEl.textContent = nextAxis;
      }
      if (nextDec !== this.lastDeclinationLabelText) {
        this.lastDeclinationLabelText = nextDec;
        this.declinationEl.textContent = nextDec;
      }
    }

    // 连续浮点步进替代 Math.round 整数跳变，消除 90/120Hz 高刷屏流星抖动
    const frameTicks = safeDt * 60;
    for (let i = this.meteors.length - 1; i >= 0; i--) {
      const m = this.meteors[i];
      if (m.delay > 0) {
        m.delay = Math.max(0, m.delay - frameTicks);
        continue;
      }
      m.x += m.vx * frameTicks;
      m.y += m.vy * frameTicks;
      m.life += frameTicks;
      if (m.life >= m.maxLife) {
        if (m.isSpecial) {
          this.meteors.splice(i, 1);
        } else {
          Object.assign(m, this.createMeteor({ delay: 420 + Math.floor(Math.random() * 480) }));
        }
      }
    }

    for (let i = this.pulseWaves.length - 1; i >= 0; i--) {
      this.pulseWaves[i].progress += safeDt * 1.1;
      if (this.pulseWaves[i].progress >= 1) {
        this.pulseWaves.splice(i, 1);
      }
    }
  }

  renderMainSky(now) {
    this.renderSceneToContext(this.ctx, this.cw, this.ch, now, { isLens: false });
  }
}

/* =========================================================================
   模块 6：PlanetariumApp (顶层协调器、智能自适应帧率调度器与插件扩展槽挂载 API)
   ========================================================================= */
class PlanetariumApp {
  constructor() {
    PlanetariumCacheHub.ensurePaperGrainInstalled();
    this.renderTier = PlanetariumCacheHub.setRenderTier(PlanetariumCacheHub.getRenderTier());
    PlanetariumCacheHub.setPaperGrainEnabled(PlanetariumCacheHub.getPaperGrainEnabled());

    this.ticketShell = document.getElementById('ticketShell');
    this.lensLockBtn = document.getElementById('lensLockBtn');
    this.upperRightSlot = document.getElementById('skyUpperRightSlot');

    this.rafId = 0;
    this.isHostPaused = false;
    this.lastTime = performance.now();
    this.lastRenderTime = 0;
    this.lastActiveBoostUntil = performance.now() + 1200;

    // 0. 初始化天文星等/光谱色库并注册主星图
    this.catalogLib = new StellarCatalogLib();
    registerBuiltInCharts(this.catalogLib);
    window.StellarLib = this.catalogLib;

    // 1. 初始化几何描边与副票倾斜齿孔渲染器
    this.geometry = new TicketGeometryRenderer(
      this.ticketShell,
      document.getElementById('ticketOuterBorderSvg'),
      document.getElementById('ticketStubDrawer'),
      document.getElementById('stubPerforationSvg')
    );

    // 2. 初始化星图引擎
    this.starfield = new StarfieldEngine({
      skyStage: document.getElementById('skyScrollStage'),
      skyCanvas: document.getElementById('starfieldCanvas'),
      scrollAxisModeLabel: document.getElementById('scrollAxisModeLabel'),
      scrollDeclinationText: document.getElementById('scrollDeclinationText'),
      catalogLib: this.catalogLib
    });

    // 3. 挂载独立通用副票展开模板包 SubTicketTemplate，并注册「系统设置」页
    this.subTicket = window.SubTicketTemplate
      ? new window.SubTicketTemplate({
          onStateChange: (isOpen) => {
            if (!isOpen) this.wakeRenderLoop(900);
          },
          onSwipeRightProgress: (progress) => {
            if (this.stubController) this.stubController.applyDragProgress(progress);
          },
          onSwipeRightCancel: () => {
            if (this.stubController) this.stubController.cancelExternalPreview();
          },
          onSwitchToStub: () => {
            if (this.stubController) this.stubController.setOpen(true);
            this.wakeRenderLoop(900);
          }
        }).mount(this.ticketShell)
      : null;

    if (this.subTicket) {
      this.subTicket.registerPage('settings', {
        title: '系统设置',
        code: 'SYS // SETTINGS',
        subtitle: 'SYSTEM & OBSERVATORY PREFERENCES',
        serial: 'SHEET NO.\nNP-20250308-SYS'
      });
    }

    // 4. 初始化望远镜擦雾与二阶升降避让控制器
    this.frostController = new FrostObservationController({
      ticketShell: this.ticketShell,
      glassSheetWrapper: document.getElementById('glassSheetWrapper'),
      frostWipeStage: document.getElementById('frostWipeStage'),
      glassFoldViewport: document.getElementById('glassFoldViewport'),
      wipedApertureCanvas: document.getElementById('wipedApertureCanvas'),
      glassContentSlot: document.getElementById('glassContentSlot'),
      scrollAxisHint: document.getElementById('scrollAxisHint'),
      starfieldEngine: this.starfield,
      geometryRenderer: this.geometry
    });

    // 5. 初始化左侧副票目录抽屉控制器
    this.stubController = new StubDrawerController({
      stubDrawer: document.getElementById('ticketStubDrawer'),
      stubBackdrop: document.getElementById('stubBackdrop'),
      leftEdgeSwipeZone: document.getElementById('leftEdgeSwipeZone'),
      geometryRenderer: this.geometry,
      onNavigate: ({ chartId, scrollX, scrollY }) => {
        if (this.subTicket && this.subTicket.isOpen) {
          this.subTicket.close('left');
        }
        if (chartId && chartId !== this.starfield.activeChartId) {
          PlanetariumCacheHub.setState('activeChartId', chartId);
          this.starfield.setActiveChart(chartId, { scrollX, scrollY });
        } else {
          this.starfield.scrollToNormalized({ x: scrollX, y: scrollY, withPulse: true });
        }
        this.wakeRenderLoop(1400);
      },
      onOpenSubTicket: (meta) => {
        if (this.subTicket) this.subTicket.open(meta);
      },
      onEdgePullOpened: () => {
        if (this.subTicket && this.subTicket.isOpen) {
          this.subTicket.close('right');
        }
        this.wakeRenderLoop(900);
      }
    });

    // 6. 初始化毛玻璃自由推拉与卡片挂载控制器
    this.glassController = new GlassSheetController({
      glassSheetWrapper: document.getElementById('glassSheetWrapper'),
      glassSheetSurface: document.getElementById('glassSheetSurface'),
      glassFrostedBgCanvas: document.getElementById('glassFrostedBgCanvas'),
      glassPullHandle: document.getElementById('glassPullHandle'),
      glassContentSlot: document.getElementById('glassContentSlot'),
      geometryRenderer: this.geometry,
      onPullStateChange: (pulling) => {
        this.frostController.setGlassPulling(pulling);
        this.wakeRenderLoop(1000);
      }
    });
    this.frostController.attachGlassController(this.glassController);

    this.bindGlobalEvents();
    this.boot();
  }

  /**
   * 立即唤醒满帧（90/120Hz）渲染循环，供手势按下、原生宿主恢复前台时 0ms 响应
   */
  wakeRenderLoop(boostMs = 800) {
    const now = performance.now();
    this.lastActiveBoostUntil = Math.max(this.lastActiveBoostUntil, now + boostMs);
    if (!this.rafId && !document.hidden && !this.isHostPaused) {
      this.lastTime = now;
      this.rafId = requestAnimationFrame((nextNow) => this.tick(nextNow));
    }
  }

  setHostPaused(paused) {
    this.isHostPaused = Boolean(paused);
    if (this.isHostPaused) {
      if (this.rafId) {
        cancelAnimationFrame(this.rafId);
        this.rafId = 0;
      }
      // 宿主切入原生插件覆盖层或退后台时，自动归零瞬态精灵/模糊与观察窗离屏缓存以释放 Skia 显存
      this.purgeTransientGpuCaches();
    } else {
      if (this.frostController && this.starfield) {
        this.frostController.allocateBuffers(this.starfield.dpr);
      }
      this.wakeRenderLoop(1000);
    }
  }

  getRenderTier() {
    return PlanetariumCacheHub.getRenderTier();
  }

  setRenderTier(nextTier) {
    const normalized = PlanetariumCacheHub.setRenderTier(nextTier);
    if (normalized === this.renderTier && this.starfield.dpr === this.starfield.resolveTargetDpr()) {
      return this.getGpuCacheStats();
    }
    this.renderTier = normalized;
    this.glassController.syncLayoutMetrics(true);
    this.starfield.initScene((dpr) => this.frostController.allocateBuffers(dpr), true);
    this.glassController.renderFrostedBackdrop(this.starfield);
    this.starfield.renderMainSky(performance.now());
    this.frostController.render(performance.now());
    this.wakeRenderLoop(1200);
    return this.getGpuCacheStats();
  }

  getPeepholeConfig() {
    return {
      enabled: this.frostController ? this.frostController.peepholeEnabled : PlanetariumCacheHub.getPeepholeEnabled(),
      stayMs: this.frostController ? this.frostController.peepholeStayMs : PlanetariumCacheHub.getPeepholeStayMs()
    };
  }

  setPeepholeConfig(cfg = {}) {
    if (this.frostController) {
      this.frostController.setPeepholeConfig(cfg);
    } else {
      if (typeof cfg.enabled === 'boolean') PlanetariumCacheHub.setPeepholeEnabled(cfg.enabled);
      if (cfg.stayMs !== undefined) PlanetariumCacheHub.setPeepholeStayMs(cfg.stayMs);
    }
    this.wakeRenderLoop(500);
    return this.getPeepholeConfig();
  }

  getPaperGrainEnabled() {
    return PlanetariumCacheHub.getPaperGrainEnabled();
  }

  setPaperGrainEnabled(enabled) {
    const flag = PlanetariumCacheHub.setPaperGrainEnabled(enabled);
    this.wakeRenderLoop(250);
    return flag;
  }

  getIdleSleepEnabled() {
    return PlanetariumCacheHub.getIdleSleepEnabled();
  }

  setIdleSleepEnabled(enabled) {
    const flag = PlanetariumCacheHub.setIdleSleepEnabled(enabled);
    if (!flag) this.wakeRenderLoop(800);
    return flag;
  }

  purgeTransientGpuCaches() {
    if (this.starfield) {
      this.starfield.releaseAllGpuBuffers({ keepActiveChart: true });
    }
    if (this.glassController) {
      this.glassController.lastFrostedKey = '';
      if (this.isHostPaused && this.glassController.frostedCanvas) {
        PlanetariumCacheHub.releaseCanvas(this.glassController.frostedCanvas);
      }
    }
    if (this.frostController && (this.isHostPaused || this.frostController.state.phase === 'IDLE')) {
      PlanetariumCacheHub.releaseCanvas(this.frostController.wipeMaskCanvas);
      PlanetariumCacheHub.releaseCanvas(this.frostController.winCompBuffer);
    }
    if (!this.isHostPaused && !document.hidden) {
      this.glassController.renderFrostedBackdrop(this.starfield);
      this.wakeRenderLoop(500);
    }
    return this.getGpuCacheStats();
  }

  getGpuCacheStats() {
    let bytes = 0;
    let offscreenCount = 0;
    const acc = (c) => {
      const b = PlanetariumCacheHub.canvasBytes(c);
      if (b > 0) {
        bytes += b;
        offscreenCount += 1;
      }
    };
    if (this.starfield) {
      bytes += PlanetariumCacheHub.canvasBytes(this.starfield.canvas);
      this.starfield.chartBitmaps.forEach((v) => v && acc(v.canvas));
      this.starfield.frostedSkyBitmaps.forEach((v) => v && acc(v.canvas));
      this.starfield.starSpriteCache.forEach((v) => v && acc(v.canvas));
      this.starfield.starLabelCache.forEach((v) => v && acc(v.canvas));
      if (this.starfield.planetBitmap) acc(this.starfield.planetBitmap.canvas);
      if (this.starfield.moonBitmap) acc(this.starfield.moonBitmap.canvas);
      if (this.starfield.brightBreathingSprite) acc(this.starfield.brightBreathingSprite.canvas);
      if (this.starfield.meteorHeadSprite) acc(this.starfield.meteorHeadSprite.canvas);
    }
    if (this.glassController && this.glassController.frostedCanvas) {
      acc(this.glassController.frostedCanvas);
    }
    if (this.frostController) {
      bytes += PlanetariumCacheHub.canvasBytes(this.frostController.canvas);
      acc(this.frostController.wipeMaskCanvas);
      acc(this.frostController.winCompBuffer);
    }
    return {
      tier: this.getRenderTier(),
      dpr: this.starfield ? Number(this.starfield.dpr.toFixed(2)) : 2,
      offscreenCount,
      estimatedMb: Number((bytes / (1024 * 1024)).toFixed(1)),
      activeChartCount: this.starfield ? this.starfield.chartBitmaps.size : 0,
      spriteCount: this.starfield ? (this.starfield.starSpriteCache.size + this.starfield.starLabelCache.size) : 0
    };
  }

  mountUpperRightSlot(elementOrHtml) {
    if (!this.upperRightSlot) return;
    this.upperRightSlot.innerHTML = '';
    if (typeof elementOrHtml === 'string') {
      this.upperRightSlot.innerHTML = elementOrHtml;
    } else if (elementOrHtml instanceof Node) {
      this.upperRightSlot.appendChild(elementOrHtml);
    }
  }

  mountGlassCards(cards) {
    if (this.glassController) this.glassController.mountCards(cards);
    this.frostController.refreshCardMetricsCache();
  }

  clearGlassCards() {
    if (this.glassController) this.glassController.clearCards();
    this.frostController.refreshCardMetricsCache();
  }

  registerStubChapter(chapterConfig) {
    return this.stubController ? this.stubController.registerNavChapter(chapterConfig) : null;
  }

  clearStubChapters() {
    if (this.stubController) this.stubController.clearPluginNav();
  }

  bindGlobalEvents() {
    // 任意手指触碰瞬间即刻唤醒满血高刷帧率
    this.ticketShell.addEventListener('pointerdown', () => this.wakeRenderLoop(1200), { passive: true });

    document.addEventListener('visibilitychange', () => {
      if (document.hidden) {
        if (this.rafId) {
          cancelAnimationFrame(this.rafId);
          this.rafId = 0;
        }
      } else {
        this.wakeRenderLoop(1200);
      }
    });

    if (this.lensLockBtn) {
      this.lensLockBtn.addEventListener('click', () => {
        const dims = this.starfield.getChartDimensions();
        if (dims.axis === 'horizontal') {
          this.starfield.scrollToNormalized({ x: 0.35, withPulse: false });
        } else {
          this.starfield.scrollToNormalized({ y: 0.14, withPulse: false });
        }
        this.starfield.triggerCelestialPulse();
        this.wakeRenderLoop(1800);
      });
    }

    this.ticketShell.addEventListener('wheel', (e) => {
      if ((this.subTicket && this.subTicket.isOpen) || this.stubController.isOpen) return;
      e.preventDefault();
      const dims = this.starfield.getChartDimensions();
      const primaryDelta = Math.abs(e.deltaX) > Math.abs(e.deltaY) ? e.deltaX : e.deltaY;
      if (dims.axis === 'horizontal') {
        this.starfield.applyMomentumScroll(primaryDelta * 0.45, 0);
      } else if (dims.axis === 'both') {
        this.starfield.applyMomentumScroll(e.deltaX * 0.45, e.deltaY * 0.45);
      } else {
        this.starfield.applyMomentumScroll(0, e.deltaY * 0.45);
      }
      this.frostController.resetStayTimer();
      this.wakeRenderLoop(1200);
    }, { passive: false });

    const resizeObserver = new ResizeObserver(() => {
      this.geometry.update(false);
      this.glassController.syncLayoutMetrics(false);
      this.starfield.initScene((dpr) => this.frostController.allocateBuffers(dpr));
      this.glassController.renderFrostedBackdrop(this.starfield);
      this.wakeRenderLoop(800);
    });
    resizeObserver.observe(this.ticketShell);
  }

  boot() {
    this.geometry.update(true);
    this.glassController.syncLayoutMetrics(true);
    this.starfield.initScene((dpr) => this.frostController.allocateBuffers(dpr));
    this.glassController.applyRatio(this.glassController.currentRatio, { immediate: true });
    this.glassController.renderFrostedBackdrop(this.starfield);
    this.wakeRenderLoop(1400);
  }

  tick(now) {
    this.rafId = 0;
    if (document.hidden || this.isHostPaused) {
      return;
    }

    // 当全屏不透明联票子页（如系统设置）打开且未处于右滑退让手势时，后台主星图零开销休眠
    if (this.subTicket && this.subTicket.isOpen && !this.subTicket.gesture) {
      return;
    }

    const isInteractive = (
      now < this.lastActiveBoostUntil ||
      this.glassController.isPulling ||
      this.glassController.isSnapping ||
      this.frostController.state.phase !== 'IDLE' ||
      this.starfield.hasActiveMotion()
    );

    const shouldSleepIdle = PlanetariumCacheHub.getIdleSleepEnabled();

    const dt = Math.min(0.05, Math.max(0.001, (now - this.lastTime) * 0.001));
    const dtMs = dt * 1000;
    this.lastTime = now;
    this.lastRenderTime = now;

    this.glassController.update(dt);
    this.starfield.update(dt, this.frostController.state.isScrollingSky);
    this.frostController.update(dt, dtMs);

    this.starfield.renderMainSky(now);
    this.glassController.renderFrostedBackdrop(this.starfield);
    this.frostController.render(now);

    if (shouldSleepIdle && !isInteractive) {
      return;
    }

    this.rafId = requestAnimationFrame((nextNow) => this.tick(nextNow));
  }
}

document.addEventListener('DOMContentLoaded', () => {
  if (document.getElementById('ticketShell')) {
    window.planetariumApp = new PlanetariumApp();
  }
});
