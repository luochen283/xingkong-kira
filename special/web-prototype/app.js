/**
 * NATIONAL PLANETARIUM — Mobile Deep Sky Ticket UI
 * 模块化星图引擎 + 天文视星等/光谱色库 + 望远镜目镜服务卡片
 *
 * 【本次核心升级】：
 * 1. 修复双卷轴割裂：默认擦玻璃模式改为 1:1 严格像素对齐 (-offsetLeft, -offsetTop)，
 *    且同步渲染行星与背景，彻底消除同一位置出现两个错位星图卷轴的问题。
 * 2. 引入天文「视星等 (Apparent Magnitude, mag 0~6)」与「光谱语义色库 (StellarCatalogLib)」：
 *    - CSS (:root) 与 Canvas 共享单一色库数据源；
 *    - 重要恒星用香槟色 (champagne)、背景呼吸星用纯白 (frost)、其余按极光青/蓝白/琥珀/玫瑰排序；
 *    - 提供标准插件导入格式 StellarLib.registerChart(manifest)，支持竖直/水平/自由双向滑动，零硬编码。
 * 3. 强化非呼吸静态背景星密度与深空层次：
 *    - 大幅提升静态背景星尺寸分布与星等层次，告别空旷感；
 *    - 雕琢天鹅座大裂谷 (Cygnus Rift) 暗尘埃吸收带、北美洲星云 (NGC 7000) 玫瑰红发射区与 Sadr 星云亮结。
 * 4. 望远镜目镜服务卡片与设置面板：
 *    - 设置中可自由切换擦玻璃模式：透视后方主星图（默认）/ 擦一擦定位最新解锁里程碑星 / 透视插件服务卡片星图；
 *    - 内置「里程碑任务星图」水平卷轴示例插件，支持即时编排、解锁或新增里程碑恒星。
 */

const CONFIG = {
  GLASS: {
    RATIO_HALF: 48,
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
    AWAKENING_SPEED: 0.72,
    STAY_DURATION_MS: 8500,
    REFOG_CLARITY_SPEED: 0.36,
    REFOG_CLOSE_SPEED: 0.42,
    MIN_COMMIT_CLARITY: 0.42,
    WINDOW_HEIGHT: 126
  },
  SKY: {
    ACTIVE_SPRING: 0.22,
    IDLE_SPRING: 0.09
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
    // 视星等分级表 (Apparent Magnitude: 数值越小越亮)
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

  /**
   * 从 :root CSS 变量同步光谱色库，保证 CSS 组件与 Canvas 渲染完全一致
   */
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
    // 兼容旧 role 命名
    const aliasMap = { milestone: 'champagne', index: 'aurora', standard: 'rigel', breathing: 'frost' };
    const resolved = aliasMap[key] || key || 'frost';
    return this.spectralTokens[resolved] || this.spectralTokens.frost;
  }

  getMagnitudeProfile(mag = 2) {
    const clamped = Math.max(0, Math.min(6, Math.round(Number(mag) || 2)));
    return this.magnitudeScale[clamped] || this.magnitudeScale[2];
  }

  /**
   * 标准化星图/插件注册接口
   * @param {Object} manifest - 约定格式：
   *   {
   *     id: string,
   *     name: string,
   *     code: string,
   *     scrollAxis: 'vertical' | 'horizontal' | 'both',
   *     extent: { widthFactor: number, heightFactor: number },
   *     showPlanet?: boolean,
   *     theme?: { riftStrength, nebulaStyle, seed },
   *     nebulae?: Array<{ rx, ry, rad, hue, sat, light, alpha, label? }>,
   *     stars: Array<{ id, name, ra, dec, rx, ry, mag, spectral, unlocked?, unlockedAt?, milestoneTitle?, labelOffset? }>,
   *     edges: Array<[string, string]>
   *   }
   */
  registerChart(manifest) {
    const normalized = {
      scrollAxis: 'vertical',
      extent: { widthFactor: 1.0, heightFactor: 1.85 },
      showPlanet: true,
      theme: { riftStrength: 0.72, seed: 20250520 },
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
      unlockedAt: 0,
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

  /**
   * 供外部插件直接生成由 CSS 渲染的星星 DOM 元素
   */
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
   内置星图数据定义（1. 主星图：天鹅座竖直卷轴；2. 插件示例：里程碑任务水平卷轴）
   ========================================================================= */
function registerBuiltInCharts(lib) {
  // 1. 主星图：天鹅座裂谷与夏季大三角（竖直卷轴）
  lib.registerChart({
    id: 'cygnus-main',
    name: '天鹅座深空卷轴',
    code: 'SEC-01 // CYGNUS RIFT',
    scrollAxis: 'vertical',
    extent: { widthFactor: 1.0, heightFactor: 1.92 },
    showPlanet: true,
    theme: {
      seed: 20250520,
      riftStrength: 0.88, // 强天鹅座大裂谷暗尘埃带
      riftAngle: 'vertical-spine'
    },
    nebulae: [
      // 北美洲星云 NGC-7000（Deneb 旁：暗调深空玫瑰红/品红发射区）
      { rx: 0.19, ry: 0.115, rad: 64, hue: 342, sat: 58, light: 44, alpha: 0.24 },
      { rx: 0.23, ry: 0.132, rad: 44, hue: 332, sat: 52, light: 52, alpha: 0.18 },
      // Sadr γ Cyg 蝴蝶星云 IC 1318（暖紫红 + 冰青交织）
      { rx: 0.44, ry: 0.18, rad: 68, hue: 204, sat: 72, light: 56, alpha: 0.22 },
      { rx: 0.47, ry: 0.172, rad: 42, hue: 340, sat: 46, light: 48, alpha: 0.14 },
      // 天鹅座恒星云（裂谷西侧亮云团）
      { rx: 0.27, ry: 0.25, rad: 74, hue: 208, sat: 66, light: 58, alpha: 0.20 },
      // 裂谷东侧银心暖金尘埃云
      { rx: 0.62, ry: 0.29, rad: 66, hue: 36, sat: 48, light: 46, alpha: 0.13 },
      // 网状星云丝状青弧（Veil Nebula 区域）
      { rx: 0.64, ry: 0.36, rad: 54, hue: 192, sat: 78, light: 56, alpha: 0.17 },
      // 南部银河星云亮结
      { rx: 0.36, ry: 0.47, rad: 70, hue: 214, sat: 64, light: 54, alpha: 0.19 },
      { rx: 0.52, ry: 0.59, rad: 66, hue: 256, sat: 46, light: 46, alpha: 0.15 }
    ],
    stars: [
      { id: 'deneb', name: 'Deneb', ra: 'RA 20h 41m', dec: 'Dec +45° 17′', rx: 0.29, ry: 0.11, mag: 1, spectral: 'champagne', unlocked: true, unlockedAt: 100, milestoneTitle: '天津四 · 初始启航', labelOffset: { x: 16, y: -8 } },
      { id: 'sadr', name: 'Sadr', ra: 'RA 20h 22m', dec: 'Dec +40° 15′', rx: 0.43, ry: 0.175, mag: 2, spectral: 'rigel', unlocked: true, unlockedAt: 120, labelOffset: { x: 14, y: -6 } },
      { id: 'vega', name: 'Vega', ra: 'RA 18h 36m', dec: 'Dec +38° 47′', rx: 0.68, ry: 0.195, mag: 0, spectral: 'aurora', unlocked: true, unlockedAt: 140, milestoneTitle: '织女一 · 主轴校准', labelOffset: { x: 16, y: -4 } },
      { id: 'albireo', name: 'Albireo', ra: 'RA 19h 30m', dec: 'Dec +27° 57′', rx: 0.46, ry: 0.255, mag: 2, spectral: 'amber', unlocked: true, unlockedAt: 160, labelOffset: { x: 14, y: 4 } },
      { id: 'altair', name: 'Altair', ra: 'RA 19h 50m', dec: 'Dec +08° 52′', rx: 0.27, ry: 0.295, mag: 1, spectral: 'champagne', unlocked: true, unlockedAt: 180, milestoneTitle: '河鼓二 · 夏季三角闭合', labelOffset: { x: 16, y: 3 } },
      { id: 'tarazed', name: 'Tarazed', ra: 'RA 19h 46m', dec: 'Dec +10° 36′', rx: 0.18, ry: 0.375, mag: 3, spectral: 'amber', unlocked: true, unlockedAt: 110, labelOffset: { x: 14, y: -4 } },
      { id: 'rasalhague', name: 'Rasalhague', ra: 'RA 17h 34m', dec: 'Dec +12° 33′', rx: 0.56, ry: 0.445, mag: 1, spectral: 'aurora', unlocked: true, unlockedAt: 150, labelOffset: { x: 15, y: -5 } },
      { id: 'alderamin', name: 'Alderamin', ra: 'RA 21h 18m', dec: 'Dec +62° 35′', rx: 0.35, ry: 0.535, mag: 2, spectral: 'rigel', unlocked: true, unlockedAt: 130, labelOffset: { x: 15, y: -4 } },
      { id: 'ngc7000-core', name: 'NGC 7000', ra: 'RA 20h 58m', dec: 'Dec +44° 20′', rx: 0.16, ry: 0.145, mag: 3, spectral: 'rose', unlocked: true, unlockedAt: 115, labelOffset: { x: 12, y: 8 } }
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
      ['alderamin', 'tarazed']
    ],
    minorConstellations: [
      {
        lines: [[0, 1], [1, 2], [2, 3]],
        points: [
          { rx: 0.12, ry: 0.21, r: 1.8, bright: true },
          { rx: 0.18, ry: 0.25, r: 1.4 },
          { rx: 0.15, ry: 0.30, r: 1.5 },
          { rx: 0.09, ry: 0.33, r: 1.4 }
        ]
      },
      {
        lines: [[0, 1], [1, 2], [1, 3]],
        points: [
          { rx: 0.76, ry: 0.28, r: 1.5 },
          { rx: 0.83, ry: 0.32, r: 1.9, bright: true },
          { rx: 0.78, ry: 0.37, r: 1.4 },
          { rx: 0.89, ry: 0.30, r: 1.3 }
        ]
      },
      {
        lines: [[0, 1], [1, 2], [2, 3]],
        points: [
          { rx: 0.68, ry: 0.45, r: 1.5 },
          { rx: 0.75, ry: 0.50, r: 1.8, bright: true },
          { rx: 0.66, ry: 0.55, r: 1.4 },
          { rx: 0.73, ry: 0.61, r: 1.5 }
        ]
      }
    ]
  });

  // 2. 内置示例插件：里程碑任务星图（水平卷轴，展示非硬编码水平滑动与服务卡片目镜）
  lib.registerChart({
    id: 'milestone-quest',
    name: '里程碑任务星图',
    code: 'PLUGIN // HORIZONTAL QUEST',
    scrollAxis: 'horizontal',
    extent: { widthFactor: 2.35, heightFactor: 1.0 },
    showPlanet: false,
    theme: {
      seed: 20261121,
      riftStrength: 0.62,
      riftAngle: 'horizontal-band'
    },
    nebulae: [
      { rx: 0.18, ry: 0.36, rad: 68, hue: 204, sat: 72, light: 54, alpha: 0.20 },
      { rx: 0.46, ry: 0.30, rad: 76, hue: 38, sat: 58, light: 48, alpha: 0.18 },
      { rx: 0.72, ry: 0.38, rad: 70, hue: 192, sat: 78, light: 54, alpha: 0.20 },
      { rx: 0.88, ry: 0.32, rad: 64, hue: 340, sat: 54, light: 48, alpha: 0.18 }
    ],
    stars: [
      { id: 'ms-1', name: 'M1 · 观测立项', ra: 'EPOCH 01', dec: 'MAG 1.2', rx: 0.14, ry: 0.34, mag: 1, spectral: 'champagne', unlocked: true, unlockedAt: 1001, milestoneTitle: '完成天文馆票券视觉基底', labelOffset: { x: 14, y: -8 } },
      { id: 'ms-2', name: 'M2 · 光谱色库', ra: 'EPOCH 02', dec: 'MAG 1.5', rx: 0.33, ry: 0.26, mag: 1, spectral: 'aurora', unlocked: true, unlockedAt: 1002, milestoneTitle: '建立视星等与光谱 CSS 调用库', labelOffset: { x: 14, y: -8 } },
      { id: 'ms-3', name: 'M3 · 裂谷星云', ra: 'EPOCH 03', dec: 'MAG 0.8', rx: 0.53, ry: 0.36, mag: 0, spectral: 'champagne', unlocked: true, unlockedAt: 1003, milestoneTitle: '点亮天鹅座裂谷与北美洲星云', labelOffset: { x: 16, y: -8 } },
      { id: 'ms-4', name: 'M4 · 望远镜目镜', ra: 'EPOCH 04', dec: 'MAG 1.8', rx: 0.72, ry: 0.28, mag: 1, spectral: 'amber', unlocked: false, unlockedAt: 0, milestoneTitle: '接入自定义插件服务卡片', labelOffset: { x: 14, y: -8 } },
      { id: 'ms-5', name: 'M5 · 终极巡天', ra: 'EPOCH 05', dec: 'MAG 0.4', rx: 0.89, ry: 0.35, mag: 0, spectral: 'rose', unlocked: false, unlockedAt: 0, milestoneTitle: '解锁全天区自由探索模式', labelOffset: { x: -78, y: -12 } }
    ],
    edges: [
      ['ms-1', 'ms-2'],
      ['ms-2', 'ms-3'],
      ['ms-3', 'ms-4'],
      ['ms-4', 'ms-5']
    ]
  });
}

/* =========================================================================
   模块 1：TicketGeometryRenderer (门票外框与副票齿孔 SVG 几何渲染器)
   ========================================================================= */
class TicketGeometryRenderer {
  constructor(ticketShell, outerBorderSvg, stubDrawer, stubPerforationSvg) {
    this.ticketShell = ticketShell;
    this.outerBorderSvg = outerBorderSvg;
    this.stubDrawer = stubDrawer;
    this.stubPerforationSvg = stubPerforationSvg;

    this.cachedShellW = 0;
    this.cachedShellH = 0;
    this.cachedStubW = 0;
    this.cachedStubH = 0;
  }

  update(force = false) {
    const shellRect = this.ticketShell.getBoundingClientRect();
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
   模块 2：StubDrawerController (左侧倾斜齿孔副票抽屉与目录导航控制器)
   ========================================================================= */
class StubDrawerController {
  constructor({ stubDrawer, stubBackdrop, leftEdgeSwipeZone, geometryRenderer, onNavigate, onStateChange }) {
    this.stubDrawer = stubDrawer;
    this.stubBackdrop = stubBackdrop;
    this.leftEdgeSwipeZone = leftEdgeSwipeZone;
    this.geometry = geometryRenderer;
    this.onNavigate = onNavigate;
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
    this.currentProgress = Math.max(0, Math.min(1.06, progress));
    const tx = -112 + this.currentProgress * 112;
    const rot = -1.5 + this.currentProgress * 3.85;
    this.stubDrawer.style.transform = `translate3d(${tx.toFixed(2)}%, 0, 0) rotate(${rot.toFixed(2)}deg)`;
    this.stubBackdrop.style.opacity = Math.min(1, this.currentProgress).toFixed(3);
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
    const primaryItems = document.querySelectorAll('.stub-primary-item');
    const blocks = document.querySelectorAll('.stub-nav-block');
    const subSlots = document.querySelectorAll('.stub-sub-slot');

    const activeHeaderIcon = document.getElementById('activeHeaderIcon');
    const activeHeaderTitle = document.getElementById('activeHeaderTitle');
    const activeHeaderCode = document.getElementById('activeHeaderCode');

    primaryItems.forEach((btn) => {
      btn.addEventListener('click', () => {
        const navId = btn.dataset.navId;
        const title = btn.dataset.title;
        const code = btn.dataset.code;
        const iconHref = btn.dataset.icon || '#icon-starburst';
        const chartId = btn.dataset.chart || 'cygnus-main';
        const scrollX = btn.dataset.scrollX !== undefined ? parseFloat(btn.dataset.scrollX) : null;
        const scrollY = btn.dataset.scrollY !== undefined ? parseFloat(btn.dataset.scrollY) : null;

        primaryItems.forEach((item) => item.classList.toggle('active', item === btn));
        blocks.forEach((blk) => {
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
    });

    subSlots.forEach((slot) => {
      slot.addEventListener('click', () => {
        subSlots.forEach((el) => el.classList.remove('active'));
        slot.classList.add('active');

        const parentBlock = slot.closest('.stub-nav-block');
        const primaryBtn = parentBlock ? parentBlock.querySelector('.stub-primary-item') : null;
        const secPrefix = primaryBtn ? primaryBtn.dataset.code.split('//')[0].trim() : 'SEC-01';

        if (primaryBtn && primaryBtn.dataset.title && activeHeaderTitle) {
          activeHeaderTitle.textContent = primaryBtn.dataset.title;
        }
        if (slot.dataset.meta && activeHeaderCode) {
          activeHeaderCode.textContent = `${secPrefix} // ${slot.dataset.meta}`;
        }
        if (slot.dataset.icon && activeHeaderIcon) {
          activeHeaderIcon.innerHTML = `<svg><use href="${slot.dataset.icon}"></use></svg>`;
        }
        const chartId = slot.dataset.chart || 'cygnus-main';
        const scrollX = slot.dataset.scrollX !== undefined ? parseFloat(slot.dataset.scrollX) : null;
        const scrollY = slot.dataset.scrollY !== undefined ? parseFloat(slot.dataset.scrollY) : null;
        if (this.onNavigate) {
          this.onNavigate({ chartId, scrollX, scrollY });
        }
      });
    });
  }
}

/* =========================================================================
   模块 3：GlassSheetController (毛玻璃面板提拉与组件注入控制器)
   ========================================================================= */
class GlassSheetController {
  constructor({ glassSheetWrapper, glassPullHandle, glassContentSlot, toggleTestContentBtn, geometryRenderer, isWindowLockedFn, onRatioChange }) {
    this.wrapper = glassSheetWrapper;
    this.pullHandle = glassPullHandle;
    this.contentSlot = glassContentSlot;
    this.toggleTestBtn = toggleTestContentBtn;
    this.geometry = geometryRenderer;
    this.isWindowLocked = isWindowLockedFn;
    this.onRatioChange = onRatioChange;

    this.currentRatio = CONFIG.GLASS.RATIO_HALF;
    this.isPulling = false;
    this.pullStartY = 0;
    this.pullStartRatio = CONFIG.GLASS.RATIO_HALF;
    this.injectedCount = 0;

    this.bindEvents();
  }

  applyRatio(ratio) {
    this.currentRatio = Math.max(CONFIG.GLASS.MIN_RATIO, Math.min(CONFIG.GLASS.MAX_RATIO, ratio));
    this.wrapper.style.setProperty('--glass-sheet-ratio', `${this.currentRatio.toFixed(2)}%`);
    if (this.onRatioChange) this.onRatioChange(this.currentRatio);
  }

  bindEvents() {
    this.pullHandle.addEventListener('pointerdown', (e) => {
      if (this.isWindowLocked && this.isWindowLocked()) return;
      e.stopPropagation();
      this.isPulling = true;
      this.pullStartY = e.clientY;
      this.pullStartRatio = this.currentRatio;
      this.wrapper.classList.add('resizing');
      this.pullHandle.setPointerCapture(e.pointerId);
    });

    this.pullHandle.addEventListener('pointermove', (e) => {
      if (!this.isPulling) return;
      const shellH = this.geometry.cachedShellH || 780;
      const deltaY = this.pullStartY - e.clientY;
      this.applyRatio(this.pullStartRatio + (deltaY / shellH) * 100);
    });

    const endPull = (e) => {
      if (!this.isPulling) return;
      this.isPulling = false;
      this.wrapper.classList.remove('resizing');
      if (e && this.pullHandle.hasPointerCapture(e.pointerId)) {
        this.pullHandle.releasePointerCapture(e.pointerId);
      }
      const snapTarget = this.currentRatio > CONFIG.GLASS.SNAP_THRESHOLD
        ? CONFIG.GLASS.RATIO_FULL
        : CONFIG.GLASS.RATIO_HALF;
      this.applyRatio(snapTarget);
    };

    this.pullHandle.addEventListener('pointerup', endPull);
    this.pullHandle.addEventListener('pointercancel', endPull);

    if (this.toggleTestBtn) {
      const demoWidgets = [
        {
          title: '天津四深空遥测 · DENEB',
          meta: 'MAG 1 // α Cyg',
          mag: 1,
          spectral: 'champagne',
          desc: '默认擦雾 1:1 透视毛玻璃正后方主星空；可在「目镜设置」切换为聚焦最新解锁星或插件服务卡片。'
        },
        {
          title: '织女一主轴校准 · VEGA',
          meta: 'MAG 0 // α Lyr',
          mag: 0,
          spectral: 'aurora',
          desc: '观察窗渐亮开启后停留 8.5s，支持按当前星图配置竖直或水平滑动，随后缓慢重凝蒙雾。'
        },
        {
          title: '河鼓二观测矩阵 · ALTAIR',
          meta: 'MAG 1 // α Aql',
          mag: 1,
          spectral: 'champagne',
          desc: '超出当前毛玻璃高度的卡片自然收折隐藏在下方毛玻璃内，上拉毛玻璃即可查看。'
        },
        {
          title: '北美洲星云光谱 · NGC-7000',
          meta: 'Hα ROSE // CYGNUS',
          mag: 2,
          spectral: 'rose',
          desc: '采用统一 CSS 星等与光谱变量库渲染，未来新插件只需按约定格式注册即可直接复用。'
        }
      ];

      this.toggleTestBtn.addEventListener('click', () => {
        if (this.injectedCount > 0) {
          this.contentSlot.innerHTML = '';
          this.injectedCount = 0;
          this.toggleTestBtn.textContent = '+ 注入测试组件 (0)';
        } else {
          demoWidgets.forEach((item, idx) => {
            const card = document.createElement('article');
            card.className = 'extensible-demo-widget';
            card.innerHTML = `
              <div class="widget-head">
                <span class="widget-title-wrap">
                  <span class="stellar-node" data-mag="${item.mag}" data-spectral="${item.spectral}"></span>
                  <strong>#${idx + 1} ${item.title}</strong>
                </span>
                <span class="widget-meta">${item.meta}</span>
              </div>
              <p class="widget-body">${item.desc}</p>
            `;
            this.contentSlot.appendChild(card);
          });
          this.injectedCount = demoWidgets.length;
          this.toggleTestBtn.textContent = `× 清空回归空白主页 (${this.injectedCount})`;
        }
      });
    }
  }
}

/* =========================================================================
   模块 4：FrostObservationController (望远镜目镜擦雾观察窗控制器)
   支持 3 种可配置观测模式：
   - 'rear-sky': 1:1 严格对齐毛玻璃正后方的主星空（修复双卷轴割裂）
   - 'latest-milestone': 望远镜目镜自动锁定并居中聚焦最新解锁的里程碑恒星
   - 'plugin-chart': 服务卡片模式，直接透视并滑动已装载的插件星图（如水平里程碑星图）
   ========================================================================= */
class FrostObservationController {
  constructor({
    ticketShell,
    glassSheetWrapper,
    frostWipeStage,
    wipedApertureCanvas,
    glassContentSlot,
    scrollAxisHint,
    starfieldEngine,
    getSettingsFn
  }) {
    this.ticketShell = ticketShell;
    this.glassWrapper = glassSheetWrapper;
    this.stage = frostWipeStage;
    this.canvas = wipedApertureCanvas;
    this.ctx = wipedApertureCanvas.getContext('2d');
    this.contentSlot = glassContentSlot;
    this.scrollAxisHint = scrollAxisHint;
    this.starfield = starfieldEngine;
    this.getSettings = getSettingsFn;

    this.bufferW = 360;
    this.bufferH = 680;
    this.foldedContentScrollY = 0;

    // 独立服务卡片星图视口偏移（当目镜透视插件星图时使用，不干扰主背景卷轴）
    this.pluginLensScroll = { x: 0, y: 0, targetX: 0, targetY: 0 };

    this.sharpSkyBuffer = document.createElement('canvas');
    this.sharpSkyCtx = this.sharpSkyBuffer.getContext('2d');
    this.lowResBlurBuffer = document.createElement('canvas');
    this.lowResBlurCtx = this.lowResBlurBuffer.getContext('2d');
    this.wipeMaskCanvas = document.createElement('canvas');
    this.wipeMaskCtx = this.wipeMaskCanvas.getContext('2d');
    this.winCompBuffer = document.createElement('canvas');
    this.winCompCtx = this.winCompBuffer.getContext('2d');

    // 5 阶段阻尼状态机: 'IDLE' | 'CREATING' | 'AWAKENING' | 'LOCKED' | 'REFOGGING'
    this.state = {
      phase: 'IDLE',
      centerY: 120,
      clarity: 0,
      targetClarity: 0,
      openRatio: 0,
      targetOpenRatio: 0,
      stayRemainingMs: 0,
      isScrollingSky: false
    };

    this.brush = { x: 0, y: 0, targetX: 0, targetY: 0, active: false };
    this.pointerId = null;
    this.gestureCtx = null;

    this.bindEvents();
  }

  isLocked() {
    return (
      this.state.phase === 'CREATING' ||
      this.state.phase === 'AWAKENING' ||
      this.state.phase === 'LOCKED'
    );
  }

  getActiveEyepieceMode() {
    return (this.getSettings && this.getSettings().eyepieceMode) || 'rear-sky';
  }

  getPluginChartId() {
    return (this.getSettings && this.getSettings().pluginChartId) || 'milestone-quest';
  }

  allocateBuffers(dpr) {
    const stageRect = this.stage.getBoundingClientRect();
    const shellRect = this.ticketShell.getBoundingClientRect();
    const targetW = Math.max(280, Math.round(stageRect.width || (shellRect.width - 32)));
    const targetH = Math.max(520, Math.round(shellRect.height * 0.85));

    if (
      this.canvas.width === Math.round(targetW * dpr) &&
      this.canvas.height === Math.round(targetH * dpr)
    ) {
      return;
    }

    this.bufferW = targetW;
    this.bufferH = targetH;

    [this.canvas, this.sharpSkyBuffer, this.wipeMaskCanvas, this.winCompBuffer].forEach((c) => {
      c.width = Math.round(this.bufferW * dpr);
      c.height = Math.round(this.bufferH * dpr);
    });
    this.canvas.style.width = `${this.bufferW}px`;
    this.canvas.style.height = `${this.bufferH}px`;

    this.ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    this.sharpSkyCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
    this.wipeMaskCtx.setTransform(dpr, 0, 0, dpr, 0, 0);
    this.winCompCtx.setTransform(dpr, 0, 0, dpr, 0, 0);

    this.lowResBlurBuffer.width = Math.max(1, Math.round(this.bufferW * 0.18));
    this.lowResBlurBuffer.height = Math.max(1, Math.round(this.bufferH * 0.18));
    this.lowResBlurCtx.imageSmoothingEnabled = true;
  }

  syncLockUI() {
    const locked = this.isLocked();
    this.glassWrapper.classList.toggle('window-locked', locked);
    this.stage.classList.toggle('window-active-mode', locked);
    if (this.scrollAxisHint) {
      this.scrollAxisHint.classList.toggle('window-scrolling', this.state.isScrollingSky);
    }
  }

  /**
   * 当切换为「定位最新解锁星」或「插件星图」时，初始化目镜聚焦位置
   */
  alignEyepieceToLatestMilestone() {
    const pluginChartId = this.getPluginChartId();
    const latest = this.starfield.getLatestUnlockedStar(pluginChartId) || this.starfield.getLatestUnlockedStar();
    if (!latest) return;
    const dims = this.starfield.getChartDimensions(latest.chartId);
    const starAbsX = latest.star.rx * dims.totalW;
    const starAbsY = latest.star.ry * dims.totalH;
    const winW = Math.max(120, this.bufferW - 24);
    const maxX = Math.max(0, dims.totalW - winW);
    const maxY = Math.max(0, dims.totalH - CONFIG.FROST.WINDOW_HEIGHT);
    this.pluginLensScroll.targetX = Math.max(0, Math.min(maxX, starAbsX - winW * 0.5));
    this.pluginLensScroll.targetY = Math.max(0, Math.min(maxY, starAbsY - CONFIG.FROST.WINDOW_HEIGHT * 0.5));
  }

  beginCreatingAt(clickX, clickY) {
    const visibleH = this.stage.clientHeight || 260;
    const halfH = CONFIG.FROST.WINDOW_HEIGHT * 0.5 + 10;
    const clampedY = Math.max(halfH, Math.min(Math.max(halfH, visibleH - halfH), clickY));

    this.state.phase = 'CREATING';
    this.state.centerY = clampedY;
    this.state.clarity = 0.08;
    this.state.targetClarity = 0.18;
    this.state.openRatio = 0.12;
    this.state.targetOpenRatio = 0.32;
    this.state.stayRemainingMs = CONFIG.FROST.STAY_DURATION_MS;
    this.contentSlot.classList.remove('gravity-dropping');

    this.brush.x = clickX;
    this.brush.y = clickY;
    this.brush.targetX = clickX;
    this.brush.targetY = clickY;
    this.brush.active = true;

    const mode = this.getActiveEyepieceMode();
    if (mode === 'latest-milestone' || mode === 'plugin-chart') {
      this.alignEyepieceToLatestMilestone();
      this.pluginLensScroll.x = this.pluginLensScroll.targetX;
      this.pluginLensScroll.y = this.pluginLensScroll.targetY;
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

    ctx.strokeStyle = 'rgba(255, 255, 255, 0.28)';
    ctx.lineWidth = 58;
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x1, y1);
    ctx.stroke();

    ctx.strokeStyle = 'rgba(255, 255, 255, 0.78)';
    ctx.lineWidth = 30;
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.lineTo(x1, y1);
    ctx.stroke();
    ctx.restore();
  }

  transitionToAwakening() {
    if (this.state.phase === 'AWAKENING' || this.state.phase === 'LOCKED') return;
    this.state.phase = 'AWAKENING';
    this.state.targetClarity = 1.0;
    this.state.targetOpenRatio = 1.0;
    this.brush.active = false;
    this.syncLockUI();
  }

  finalizeLockOpen() {
    this.state.phase = 'LOCKED';
    this.state.clarity = 1;
    this.state.targetClarity = 1;
    this.state.openRatio = 1;
    this.state.targetOpenRatio = 1;
    this.state.stayRemainingMs = CONFIG.FROST.STAY_DURATION_MS;

    this.wipeMaskCtx.fillStyle = 'rgba(255, 255, 255, 1)';
    this.wipeMaskCtx.fillRect(0, 0, this.bufferW, this.bufferH);
    this.starfield.triggerPulseWave();
    this.syncLockUI();
  }

  resetStayTimer() {
    if (this.state.phase === 'LOCKED' || this.state.phase === 'AWAKENING') {
      this.state.stayRemainingMs = CONFIG.FROST.STAY_DURATION_MS;
    }
  }

  bindEvents() {
    this.stage.addEventListener('pointerdown', (e) => {
      if (e.target.closest('button, a, input, select, textarea, [data-interactive="true"]')) {
        return;
      }

      const rect = this.stage.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;

      this.pointerId = e.pointerId;
      this.stage.setPointerCapture(e.pointerId);

      if (this.state.phase === 'LOCKED' || this.state.phase === 'AWAKENING') {
        this.state.isScrollingSky = true;
        this.state.stayRemainingMs = CONFIG.FROST.STAY_DURATION_MS;
        this.syncLockUI();

        this.gestureCtx = {
          mode: 'SCROLL_LENS_TARGET',
          startClientX: e.clientX,
          startClientY: e.clientY,
          lastClientX: e.clientX,
          lastClientY: e.clientY,
          baseSkyX: this.starfield.targetScrollX,
          baseSkyY: this.starfield.targetScrollY,
          basePluginX: this.pluginLensScroll.targetX,
          basePluginY: this.pluginLensScroll.targetY,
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
      if (this.pointerId !== e.pointerId || !this.gestureCtx) return;

      const rect = this.stage.getBoundingClientRect();
      const x = e.clientX - rect.left;
      const y = e.clientY - rect.top;

      if (this.gestureCtx.mode === 'SCROLL_LENS_TARGET') {
        const deltaX = this.gestureCtx.startClientX - e.clientX;
        const deltaY = this.gestureCtx.startClientY - e.clientY;
        this.gestureCtx.velocityX = this.gestureCtx.lastClientX - e.clientX;
        this.gestureCtx.velocityY = this.gestureCtx.lastClientY - e.clientY;
        this.gestureCtx.lastClientX = e.clientX;
        this.gestureCtx.lastClientY = e.clientY;

        const mode = this.getActiveEyepieceMode();
        if (mode === 'rear-sky') {
          this.starfield.setDampedTargetScroll(
            this.gestureCtx.baseSkyX + deltaX * 1.15,
            this.gestureCtx.baseSkyY + deltaY * 1.15
          );
        } else {
          // 在插件星图或聚焦模式下滑动目镜内部视口
          const pluginChartId = this.getPluginChartId();
          const dims = this.starfield.getChartDimensions(pluginChartId);
          const winW = Math.max(120, this.bufferW - 24);
          const maxX = Math.max(0, dims.totalW - winW);
          const maxY = Math.max(0, dims.totalH - CONFIG.FROST.WINDOW_HEIGHT);
          this.pluginLensScroll.targetX = Math.max(0, Math.min(maxX, this.gestureCtx.basePluginX + deltaX * 1.15));
          this.pluginLensScroll.targetY = Math.max(0, Math.min(maxY, this.gestureCtx.basePluginY + deltaY * 1.15));
        }

        this.state.stayRemainingMs = CONFIG.FROST.STAY_DURATION_MS;
        return;
      }

      const dx = x - this.gestureCtx.lastX;
      const dy = y - this.gestureCtx.lastY;
      const stepDist = Math.hypot(dx, dy);
      const totalDx = Math.abs(x - this.gestureCtx.startX);
      const totalDy = Math.abs(y - this.gestureCtx.startY);
      const elapsedMs = performance.now() - this.gestureCtx.downTime;

      if (this.gestureCtx.mode === 'DETECTING') {
        if (elapsedMs <= CONFIG.FROST.DETECT_WINDOW_MS && totalDx > 8 && totalDx >= totalDy * 0.72) {
          this.gestureCtx.mode = 'WIPING_CREATE';
          this.beginCreatingAt(this.gestureCtx.startX, this.gestureCtx.startY);
          this.brush.targetX = x;
          this.brush.targetY = y;
          this.gestureCtx.wipeAccumDist += stepDist;
        } else if (totalDy > 14 && totalDy > totalDx * 1.4) {
          this.gestureCtx.mode = 'SCROLL_FOLDED_CONTENT';
        }
      } else if (this.gestureCtx.mode === 'WIPING_CREATE') {
        this.brush.targetX = x;
        this.brush.targetY = y;
        this.gestureCtx.wipeAccumDist += stepDist;

        const normDist = Math.min(1, this.gestureCtx.wipeAccumDist / CONFIG.FROST.REQUIRED_WIPE_DIST);
        const dampedProgress = 1 - Math.pow(1 - normDist, 1.65);

        this.state.targetClarity = Math.min(0.96, 0.16 + dampedProgress * 0.82);
        this.state.targetOpenRatio = Math.min(1.0, 0.32 + dampedProgress * 0.68);

        if (normDist >= 0.98) {
          this.transitionToAwakening();
          this.gestureCtx.mode = 'SCROLL_LENS_TARGET';
          this.gestureCtx.startClientX = e.clientX;
          this.gestureCtx.startClientY = e.clientY;
          this.gestureCtx.lastClientX = e.clientX;
          this.gestureCtx.lastClientY = e.clientY;
          this.gestureCtx.baseSkyX = this.starfield.targetScrollX;
          this.gestureCtx.baseSkyY = this.starfield.targetScrollY;
          this.gestureCtx.basePluginX = this.pluginLensScroll.targetX;
          this.gestureCtx.basePluginY = this.pluginLensScroll.targetY;
          this.gestureCtx.velocityX = 0;
          this.gestureCtx.velocityY = 0;
          this.state.isScrollingSky = true;
          this.syncLockUI();
        }
      } else if (this.gestureCtx.mode === 'SCROLL_FOLDED_CONTENT') {
        const maxFoldScroll = Math.max(0, this.contentSlot.scrollHeight - this.stage.clientHeight + 24);
        const deltaY = this.gestureCtx.startY - y;
        this.foldedContentScrollY = Math.max(0, Math.min(maxFoldScroll, this.gestureCtx.baseFoldScrollY + deltaY));
      }

      this.gestureCtx.lastX = x;
      this.gestureCtx.lastY = y;
    });

    const finishPointer = (e) => {
      if (this.pointerId !== e.pointerId) return;
      if (this.stage.hasPointerCapture(e.pointerId)) {
        this.stage.releasePointerCapture(e.pointerId);
      }

      if (this.gestureCtx) {
        if (this.gestureCtx.mode === 'WIPING_CREATE') {
          this.brush.active = false;
          if (this.state.targetClarity >= CONFIG.FROST.MIN_COMMIT_CLARITY) {
            this.transitionToAwakening();
          } else {
            this.state.phase = 'REFOGGING';
            this.syncLockUI();
          }
        } else if (this.gestureCtx.mode === 'SCROLL_LENS_TARGET') {
          const mode = this.getActiveEyepieceMode();
          if (mode === 'rear-sky') {
            this.starfield.applyMomentumScroll(
              (this.gestureCtx.velocityX || 0) * 3.0,
              (this.gestureCtx.velocityY || 0) * 3.0
            );
          }
          this.state.isScrollingSky = false;
          this.state.stayRemainingMs = CONFIG.FROST.STAY_DURATION_MS;
          this.syncLockUI();
        }
      }

      this.pointerId = null;
      this.gestureCtx = null;
    };

    this.stage.addEventListener('pointerup', finishPointer);
    this.stage.addEventListener('pointercancel', finishPointer);
  }

  update(dt, dtMs) {
    // 平滑更新插件目镜内部滚动
    this.pluginLensScroll.x += (this.pluginLensScroll.targetX - this.pluginLensScroll.x) * 0.16;
    this.pluginLensScroll.y += (this.pluginLensScroll.targetY - this.pluginLensScroll.y) * 0.16;

    if (this.state.phase === 'CREATING') {
      if (this.brush.active) {
        const prevX = this.brush.x;
        const prevY = this.brush.y;
        this.brush.x += (this.brush.targetX - this.brush.x) * CONFIG.FROST.BRUSH_DAMPING;
        this.brush.y += (this.brush.targetY - this.brush.y) * CONFIG.FROST.BRUSH_DAMPING;
        if (Math.hypot(this.brush.x - prevX, this.brush.y - prevY) > 0.2) {
          this.addStrokeToMask(prevX, prevY, this.brush.x, this.brush.y);
        }
      }
      this.state.clarity += (this.state.targetClarity - this.state.clarity) * Math.min(1, dt * CONFIG.FROST.CLARITY_LERP_SPEED);
      this.state.openRatio += (this.state.targetOpenRatio - this.state.openRatio) * Math.min(1, dt * (CONFIG.FROST.CLARITY_LERP_SPEED + 0.8));
    } else if (this.state.phase === 'AWAKENING') {
      this.state.clarity = Math.min(1, this.state.clarity + dt * CONFIG.FROST.AWAKENING_SPEED);
      this.state.openRatio = Math.min(1, this.state.openRatio + dt * (CONFIG.FROST.AWAKENING_SPEED * 1.15));

      this.wipeMaskCtx.fillStyle = `rgba(255, 255, 255, ${(dt * 3.2).toFixed(3)})`;
      this.wipeMaskCtx.fillRect(0, 0, this.bufferW, this.bufferH);

      if (this.state.clarity >= 0.995) {
        this.finalizeLockOpen();
      }
    } else if (this.state.phase === 'LOCKED') {
      if (!this.state.isScrollingSky) {
        this.state.stayRemainingMs -= dtMs;
      }
      if (this.state.stayRemainingMs <= 0) {
        this.state.phase = 'REFOGGING';
        this.syncLockUI();
        if (this.contentSlot.children.length > 0) {
          this.contentSlot.classList.remove('gravity-dropping');
          void this.contentSlot.offsetWidth;
          this.contentSlot.classList.add('gravity-dropping');
        }
      }
    } else if (this.state.phase === 'REFOGGING') {
      this.state.clarity = Math.max(0, this.state.clarity - dt * CONFIG.FROST.REFOG_CLARITY_SPEED);
      this.state.openRatio = Math.max(0, this.state.openRatio - dt * CONFIG.FROST.REFOG_CLOSE_SPEED);
      if (this.state.openRatio <= 0.01 && this.state.clarity <= 0.01) {
        this.state.phase = 'IDLE';
        this.state.clarity = 0;
        this.state.openRatio = 0;
        this.syncLockUI();
      }
    }

    this.updateSlotAvoidance();
  }

  updateSlotAvoidance() {
    const children = Array.from(this.contentSlot.children);
    if (children.length === 0) return;

    this.contentSlot.style.transform = `translate3d(0, ${(-this.foldedContentScrollY).toFixed(1)}px, 0)`;

    const ratio = this.state.openRatio;
    const winCenterLocalY = this.state.centerY + this.foldedContentScrollY;
    const pushDist = (CONFIG.FROST.WINDOW_HEIGHT * 0.54) * ratio;

    children.forEach((el) => {
      if (ratio <= 0.01) {
        el.style.transform = '';
        return;
      }
      const elMid = el.offsetTop + el.offsetHeight * 0.5;
      const shiftY = elMid < winCenterLocalY ? -pushDist * 0.65 : pushDist * 1.05;
      el.style.setProperty('--drop-start-y', `${shiftY.toFixed(1)}px`);
      el.style.transform = `translate3d(0, ${shiftY.toFixed(1)}px, 0)`;
    });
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
    this.ctx.clearRect(0, 0, this.bufferW, this.bufferH);
    if (this.state.phase === 'IDLE' || this.state.openRatio <= 0.01) return;

    const stageRect = this.stage.getBoundingClientRect();
    const shellRect = this.ticketShell.getBoundingClientRect();
    const offsetLeft = stageRect.left - shellRect.left;
    const offsetTop = stageRect.top - shellRect.top;

    const padX = 12;
    const winW = Math.max(120, this.bufferW - padX * 2);
    const winH = CONFIG.FROST.WINDOW_HEIGHT;
    const winX = padX;
    const winY = this.state.centerY - winH * 0.5;
    const chamfer = 9;

    const c = Math.max(0, Math.min(1, this.state.clarity));
    const mode = this.getActiveEyepieceMode();
    const pluginChartId = this.getPluginChartId();

    // 1. 渲染观察窗内的清晰星图
    this.sharpSkyCtx.clearRect(0, 0, this.bufferW, this.bufferH);
    this.sharpSkyCtx.save();

    if (mode === 'rear-sky') {
      // 【修复点 1】：严格 1:1 像素对齐 (-offsetLeft, -offsetTop)，消除双卷轴错位割裂
      this.sharpSkyCtx.translate(-offsetLeft, -offsetTop);
      this.starfield.renderSceneToContext(this.sharpSkyCtx, this.starfield.cw, this.starfield.ch, now, {
        isLens: true,
        renderPlanet: true
      });
    } else if (mode === 'latest-milestone') {
      // 【望远镜目镜聚焦模式】：自动锁定并居中最新解锁的里程碑恒星
      const latest = this.starfield.getLatestUnlockedStar(pluginChartId) || this.starfield.getLatestUnlockedStar();
      const targetChartId = latest ? latest.chartId : pluginChartId;
      const dims = this.starfield.getChartDimensions(targetChartId);
      const starAbsX = latest ? latest.star.rx * dims.totalW : dims.totalW * 0.5;
      const starAbsY = latest ? latest.star.ry * dims.totalH : dims.totalH * 0.5;

      this.sharpSkyCtx.fillStyle = 'hsl(232, 46%, 3.6%)';
      this.sharpSkyCtx.fillRect(winX, winY, winW, winH);

      const camScrollX = starAbsX - (winX + winW * 0.5);
      const camScrollY = starAbsY - (winY + winH * 0.5);
      this.starfield.renderSceneToContext(this.sharpSkyCtx, this.bufferW, this.bufferH, now, {
        isLens: true,
        chartId: targetChartId,
        overrideScrollX: camScrollX,
        overrideScrollY: camScrollY,
        highlightStarId: latest ? latest.star.id : null,
        renderPlanet: false
      });

      // 绘制望远镜光学聚焦准星环
      const cx = winX + winW * 0.5;
      const cy = winY + winH * 0.5;
      const pulse = 1 + Math.sin(now * 0.004) * 0.08;
      this.sharpSkyCtx.strokeStyle = 'hsla(42, 90%, 84%, 0.65)';
      this.sharpSkyCtx.lineWidth = 1;
      this.sharpSkyCtx.setLineDash([4, 4]);
      this.sharpSkyCtx.beginPath();
      this.sharpSkyCtx.arc(cx, cy, 24 * pulse, 0, Math.PI * 2);
      this.sharpSkyCtx.stroke();
      this.sharpSkyCtx.setLineDash([]);
    } else {
      // 【服务卡片 · 插件星图模式】：透视并可水平滑动的里程碑任务星图
      this.sharpSkyCtx.fillStyle = 'hsl(232, 48%, 3.8%)';
      this.sharpSkyCtx.fillRect(winX, winY, winW, winH);
      this.sharpSkyCtx.translate(winX, winY);
      this.starfield.renderSceneToContext(this.sharpSkyCtx, winW, winH, now, {
        isLens: true,
        chartId: pluginChartId,
        overrideScrollX: this.pluginLensScroll.x,
        overrideScrollY: this.pluginLensScroll.y,
        renderPlanet: false
      });
    }
    this.sharpSkyCtx.restore();

    // 2. 合成模糊雾气与笔触蒙版
    this.winCompCtx.clearRect(0, 0, this.bufferW, this.bufferH);
    this.winCompCtx.save();
    this.traceChamferRect(this.winCompCtx, winX, winY, winW, winH, chamfer);
    this.winCompCtx.clip();

    if (c < 0.99) {
      this.lowResBlurCtx.clearRect(0, 0, this.lowResBlurBuffer.width, this.lowResBlurBuffer.height);
      this.lowResBlurCtx.drawImage(this.sharpSkyBuffer, 0, 0, this.lowResBlurBuffer.width, this.lowResBlurBuffer.height);

      this.winCompCtx.globalAlpha = 1;
      this.winCompCtx.drawImage(this.lowResBlurBuffer, 0, 0, this.bufferW, this.bufferH);

      this.winCompCtx.globalAlpha = Math.pow(c, 1.35);
      this.winCompCtx.drawImage(this.sharpSkyBuffer, 0, 0, this.bufferW, this.bufferH);

      const mistAlpha = (1 - c) * 0.54;
      this.winCompCtx.globalAlpha = 1;
      this.winCompCtx.fillStyle = `hsla(216, 38%, 68%, ${mistAlpha.toFixed(3)})`;
      this.winCompCtx.fillRect(winX, winY, winW, winH);
    } else {
      this.winCompCtx.globalAlpha = 1;
      this.winCompCtx.drawImage(this.sharpSkyBuffer, 0, 0, this.bufferW, this.bufferH);
    }

    if (this.state.phase === 'CREATING' || this.state.phase === 'AWAKENING') {
      this.winCompCtx.globalCompositeOperation = 'destination-in';
      this.winCompCtx.drawImage(this.wipeMaskCanvas, 0, 0, this.bufferW, this.bufferH);
    } else if (this.state.phase === 'REFOGGING') {
      this.winCompCtx.globalCompositeOperation = 'destination-in';
      const fadeAlpha = Math.min(1, this.state.openRatio * 1.15);
      this.winCompCtx.fillStyle = `rgba(255, 255, 255, ${fadeAlpha.toFixed(3)})`;
      this.winCompCtx.fillRect(winX, winY, winW, winH);
    }
    this.winCompCtx.restore();

    this.ctx.drawImage(this.winCompBuffer, 0, 0, this.bufferW, this.bufferH);

    // 3. 绘制冰川薄荷青折射切角边框与目镜状态 HUD
    const alpha = Math.min(1, this.state.openRatio);
    this.ctx.save();
    this.traceChamferRect(this.ctx, winX, winY, winW, winH, chamfer);
    this.ctx.strokeStyle = `hsla(192, 88%, 86%, ${(alpha * (0.28 + c * 0.48)).toFixed(3)})`;
    this.ctx.lineWidth = 1.2;
    this.ctx.stroke();

    if (this.state.phase === 'AWAKENING' || this.state.phase === 'LOCKED') {
      const stayRatio = Math.max(0, Math.min(1, this.state.stayRemainingMs / CONFIG.FROST.STAY_DURATION_MS));
      const barW = (winW - chamfer * 2) * stayRatio;

      this.ctx.strokeStyle = mode === 'latest-milestone'
        ? 'hsla(42, 92%, 86%, 0.90)'
        : 'hsla(192, 92%, 88%, 0.88)';
      this.ctx.lineWidth = 1.8;
      this.ctx.beginPath();
      this.ctx.moveTo(winX + chamfer, winY);
      this.ctx.lineTo(winX + chamfer + barW, winY);
      this.ctx.stroke();

      this.ctx.font = '500 7.5px "JetBrains Mono", Consolas, monospace';
      this.ctx.fillStyle = 'hsla(194, 82%, 88%, 0.82)';

      let leftLabel = '';
      if (this.state.phase === 'AWAKENING') {
        leftLabel = `CLEARING EYEPIECE // ${(c * 100).toFixed(0)}%`;
      } else if (mode === 'latest-milestone') {
        const latest = this.starfield.getLatestUnlockedStar(pluginChartId) || this.starfield.getLatestUnlockedStar();
        leftLabel = latest ? `LOCKED: ${latest.star.name} // ${(this.state.stayRemainingMs / 1000).toFixed(1)}s` : `EYEPIECE LOCKED`;
      } else if (mode === 'plugin-chart') {
        leftLabel = `PLUGIN CARD // ${(this.state.stayRemainingMs / 1000).toFixed(1)}s`;
      } else {
        leftLabel = `REAR SKY 1:1 // ${(this.state.stayRemainingMs / 1000).toFixed(1)}s`;
      }
      this.ctx.fillText(leftLabel, winX + 10, winY + 13);

      this.ctx.fillStyle = this.state.isScrollingSky
        ? 'hsla(192, 95%, 92%, 0.95)'
        : 'hsla(212, 55%, 82%, 0.68)';
      this.ctx.textAlign = 'right';

      let rightHint = '↕ 滑动操控后方星图';
      if (mode === 'latest-milestone') {
        const latest = this.starfield.getLatestUnlockedStar(pluginChartId) || this.starfield.getLatestUnlockedStar();
        rightHint = latest && latest.star.milestoneTitle ? `✦ ${latest.star.milestoneTitle}` : '✦ 已锁定最新解锁星';
      } else if (mode === 'plugin-chart') {
        rightHint = '↔ 左右滑动浏览插件里程碑星轨';
      } else if (this.starfield.getActiveChart().scrollAxis === 'horizontal') {
        rightHint = '↔ 左右滑动操控后方星图';
      }
      this.ctx.fillText(rightHint, winX + winW - 10, winY + winH - 7);
    }
    this.ctx.restore();
  }
}

/* =========================================================================
   模块 5：StarfieldEngine (支持竖直/水平/自由双向卷轴、视星等渲染、
           丰富静态背景星与天鹅座大裂谷/北美洲星云层次的高 DPI 星图引擎)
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
    this.dpr = Math.min(Math.max(window.devicePixelRatio || 2, 2.25), 3);

    this.activeChartId = 'cygnus-main';

    // 双向卷轴状态（不硬编码竖直方向）
    this.targetScrollX = 0;
    this.currentScrollX = 0;
    this.targetScrollY = 0;
    this.currentScrollY = 0;
    this.scrollVelocityX = 0;
    this.scrollVelocityY = 0;

    // 按 chartId 缓存离屏星云/裂谷/静态背景星位图
    this.chartBitmaps = new Map();
    this.planetBitmap = null;

    // 纯白背景呼吸星（仅呼吸星使用纯白）
    this.breathingStars = [];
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
    const hf = (chart && chart.extent && chart.extent.heightFactor) || 1.85;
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

  getLatestUnlockedStar(preferredChartId = null) {
    const searchOrder = preferredChartId
      ? [this.lib.getChart(preferredChartId), this.getActiveChart()].filter(Boolean)
      : [this.getActiveChart(), ...this.lib.listCharts()];

    for (const chart of searchOrder) {
      const unlocked = chart.stars.filter((s) => s.unlocked !== false);
      if (unlocked.length > 0) {
        unlocked.sort((a, b) => (b.unlockedAt || 0) - (a.unlockedAt || 0));
        return { chartId: chart.id, chart, star: unlocked[0] };
      }
    }
    return null;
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

  initScene(onBuffersResize) {
    const rect = this.skyStage.getBoundingClientRect();
    const newCw = Math.max(260, Math.round(rect.width));
    const newCh = Math.max(460, Math.round(rect.height));
    this.dpr = Math.min(Math.max(window.devicePixelRatio || 2, 2.25), 3);

    if (newCw === this.cw && newCh === this.ch && this.chartBitmaps.size > 0) {
      return;
    }

    this.cw = newCw;
    this.ch = newCh;

    this.canvas.width = Math.round(this.cw * this.dpr);
    this.canvas.height = Math.round(this.ch * this.dpr);
    this.ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);

    if (onBuffersResize) onBuffersResize(this.dpr);

    this.chartBitmaps.clear();
    this.lib.listCharts().forEach((c) => this.ensureChartBitmap(c.id));
    this.planetBitmap = this.buildPlanetBitmap(this.cw, this.dpr);

    if (this.breathingStars.length === 0) {
      // 仅背景呼吸星：统一使用纯白微冷色 (frost)
      const rand = this.createSeededRandom(20250918);
      for (let i = 0; i < 240; i++) {
        const magRoll = rand();
        const isBright = magRoll < 0.14;
        const isMedium = magRoll >= 0.14 && magRoll < 0.44;
        this.breathingStars.push({
          rx: rand(),
          ry: rand(),
          r: isBright ? 1.55 + rand() * 0.95 : isMedium ? 0.95 + rand() * 0.55 : 0.55 + rand() * 0.4,
          baseAlpha: isBright ? 0.72 + rand() * 0.24 : isMedium ? 0.42 + rand() * 0.34 : 0.22 + rand() * 0.30,
          speed: 0.9 + rand() * 2.4,
          phase: rand() * Math.PI * 2,
          parallax: isBright ? 0.92 : isMedium ? 0.80 : 0.68,
          isBright
        });
      }

      this.meteors = [
        this.createMeteor({ x: this.cw * 0.82, y: this.ch * 0.08, vx: -4.2, vy: 2.2, len: 118, alpha: 0.95, delay: 12 }),
        this.createMeteor({ x: this.cw * 0.14, y: this.ch * 0.34, vx: 3.3, vy: 1.4, len: 74, alpha: 0.78, delay: 55 })
      ];
    }
  }

  ensureChartBitmap(chartId) {
    if (this.chartBitmaps.has(chartId)) return this.chartBitmaps.get(chartId);
    const chart = this.lib.getChart(chartId);
    if (!chart || this.cw <= 0 || this.ch <= 0) return null;
    const dims = this.getChartDimensions(chartId);
    const bmp = this.buildMilkyWayBitmap(dims.totalW, dims.totalH, this.dpr, chart);
    this.chartBitmaps.set(chartId, bmp);
    return bmp;
  }

  /**
   * 强化版银河、天鹅座大裂谷暗尘埃带、特色星云区与丰富非呼吸背景星渲染
   */
  buildMilkyWayBitmap(totalWidth, totalHeight, pixelRatio, chart) {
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

    const isHorizontalBand = chart.theme && chart.theme.riftAngle === 'horizontal-band';
    const getSpineCoord = (t) => {
      if (isHorizontalBand) {
        return {
          x: t * totalWidth,
          y: totalHeight * (0.36 + 0.12 * Math.sin(t * Math.PI * 1.6))
        };
      }
      return {
        x: totalWidth * (0.48 - 0.15 * Math.sin(t * Math.PI * 1.35) + 0.08 * Math.cos(t * Math.PI * 2.3)),
        y: t * totalHeight
      };
    };

    const baseScale = Math.min(totalWidth, totalHeight) / 380;

    // 1. 多层次银河星云辉光（消除单一纯蓝，加入深靛紫、冰川青、暖金微尘）
    octx.save();
    octx.globalCompositeOperation = 'screen';
    const cloudCount = Math.round(135 * ((totalWidth * totalHeight) / (390 * 780)));
    for (let i = 0; i < Math.max(95, cloudCount); i++) {
      const t = rand();
      const spine = getSpineCoord(t);
      const spread = (isHorizontalBand ? totalHeight : totalWidth) * 0.21;
      const sx = spine.x + (isHorizontalBand ? gauss() * 32 : gauss() * spread);
      const sy = spine.y + (isHorizontalBand ? gauss() * spread : gauss() * 32);
      const r = (34 + rand() * 88) * baseScale;

      const paletteRoll = rand();
      let hue = 222;
      let sat = 60;
      let light = 44;
      let alpha = 0.024 + rand() * 0.04;
      if (paletteRoll < 0.24) {
        // 冰川青星云翼
        hue = 196 + Math.round(rand() * 14);
        sat = 74;
        light = 52;
      } else if (paletteRoll < 0.42) {
        // 暗紫罗兰深空尘
        hue = 246 + Math.round(rand() * 18);
        sat = 52;
        light = 38;
      } else if (paletteRoll < 0.54) {
        // 银心微暖香槟星尘
        hue = 36 + Math.round(rand() * 10);
        sat = 48;
        light = 42;
        alpha *= 0.72;
      } else {
        hue = 216 + Math.round(rand() * 14);
        sat = 64;
        light = 44;
      }

      const g = octx.createRadialGradient(sx, sy, 0, sx, sy, r);
      g.addColorStop(0, `hsla(${hue}, ${sat}%, ${light}%, ${(alpha * 1.65).toFixed(3)})`);
      g.addColorStop(0.48, `hsla(${hue + 6}, ${Math.max(20, sat - 10)}%, ${Math.max(12, light - 14)}%, ${(alpha * 0.72).toFixed(3)})`);
      g.addColorStop(1, 'hsla(232, 60%, 8%, 0)');
      octx.fillStyle = g;
      octx.beginPath();
      octx.arc(sx, sy, r, 0, Math.PI * 2);
      octx.fill();
    }

    // 2. 突出重点深空天体星云（北美洲星云 NGC-7000 / Sadr IC 1318 / 亮星云结）
    (chart.nebulae || []).forEach((n) => {
      const nx = n.rx * totalWidth;
      const ny = n.ry * totalHeight;
      for (let j = 0; j < 14; j++) {
        const ox = nx + gauss() * n.rad * 0.42;
        const oy = ny + gauss() * n.rad * 0.42;
        const kr = (12 + rand() * 34) * baseScale;
        const kg = octx.createRadialGradient(ox, oy, 0, ox, oy, kr);
        kg.addColorStop(0, `hsla(${n.hue}, ${n.sat}%, ${Math.min(82, n.light + 18)}%, ${(n.alpha * 0.52).toFixed(3)})`);
        kg.addColorStop(0.5, `hsla(${n.hue + 6}, ${Math.max(24, n.sat - 8)}%, ${n.light}%, ${(n.alpha * 0.24).toFixed(3)})`);
        kg.addColorStop(1, 'transparent');
        octx.fillStyle = kg;
        octx.beginPath();
        octx.arc(ox, oy, kr, 0, Math.PI * 2);
        octx.fill();
      }
    });
    octx.restore();

    // 3. 雕琢「天鹅座大裂谷 (Cygnus Rift)」暗尘埃吸收带：撕开银河中轴，制造深邃明暗反差
    const riftStrength = (chart.theme && chart.theme.riftStrength) || 0.75;
    if (riftStrength > 0.05) {
      octx.save();
      octx.globalCompositeOperation = 'source-over';
      for (let i = 0; i < 68; i++) {
        const t = 0.06 + (i / 67) * 0.88;
        const spine = getSpineCoord(t);
        const jitter = Math.sin(t * Math.PI * 5.2) * 14 + gauss() * 7;
        const rx = spine.x + (isHorizontalBand ? gauss() * 14 : jitter);
        const ry = spine.y + (isHorizontalBand ? jitter : gauss() * 14);
        const darkR = (20 + rand() * 36) * baseScale;

        const dg = octx.createRadialGradient(rx, ry, 0, rx, ry, darkR);
        dg.addColorStop(0, `hsla(236, 56%, 2.2%, ${(0.56 * riftStrength).toFixed(3)})`);
        dg.addColorStop(0.55, `hsla(248, 42%, 4.2%, ${(0.28 * riftStrength).toFixed(3)})`);
        dg.addColorStop(1, 'hsla(234, 50%, 3%, 0)');
        octx.fillStyle = dg;
        octx.beginPath();
        octx.arc(rx, ry, darkR, 0, Math.PI * 2);
        octx.fill();
      }
      octx.restore();
    }

    // 4. 丰富非呼吸静态背景星：大幅提升清晰度、尺寸梯度与星等层次（告别空旷感）
    const areaRatio = (totalWidth * totalHeight) / (390 * 780);
    const bandStarCount = Math.round(2300 * Math.max(1, areaRatio));
    for (let i = 0; i < bandStarCount; i++) {
      const t = rand();
      const spine = getSpineCoord(t);
      const spreadSigma = (isHorizontalBand ? totalHeight : totalWidth) * (0.08 + 0.19 * Math.pow(rand(), 1.35));
      const offset = gauss() * spreadSigma;
      const sx = isHorizontalBand ? spine.x + gauss() * 24 : spine.x + offset;
      const sy = isHorizontalBand ? spine.y + offset : spine.y + gauss() * 24;
      if (sx < 0 || sx > totalWidth || sy < 0 || sy > totalHeight) continue;

      // 裂谷中心稍微稀疏一点，增强裂谷暗带的自然天文观感
      const inRiftCore = Math.abs(offset) < 16 && rand() < riftStrength * 0.52;
      if (inRiftCore) continue;

      const magRoll = rand();
      let sr;
      let sa;
      if (magRoll < 0.055) {
        // 4等静态亮背景星（带微弱光晕，让画面饱满不空）
        sr = 1.45 + rand() * 0.7;
        sa = 0.72 + rand() * 0.25;
      } else if (magRoll < 0.28) {
        // 5等中等清晰静态星
        sr = 0.88 + rand() * 0.55;
        sa = 0.46 + rand() * 0.36;
      } else {
        // 6等微细银砂星点
        sr = 0.45 + rand() * 0.42;
        sa = 0.20 + rand() * 0.34;
      }

      const tintRoll = rand();
      const hue = tintRoll < 0.15 ? 40 : tintRoll < 0.32 ? 194 : 210 + Math.round(rand() * 18);
      const sat = tintRoll < 0.15 ? 64 : tintRoll < 0.32 ? 78 : 54;

      if (magRoll < 0.055) {
        const g = octx.createRadialGradient(sx, sy, 0, sx, sy, sr * 3.1);
        g.addColorStop(0, `hsla(${hue}, ${sat}%, 96%, ${sa})`);
        g.addColorStop(0.45, `hsla(${hue}, ${sat}%, 78%, ${(sa * 0.32).toFixed(3)})`);
        g.addColorStop(1, 'transparent');
        octx.fillStyle = g;
        octx.beginPath();
        octx.arc(sx, sy, sr * 3.1, 0, Math.PI * 2);
        octx.fill();
      }

      octx.fillStyle = `hsla(${hue}, ${sat}%, 92%, ${sa.toFixed(3)})`;
      octx.beginPath();
      octx.arc(sx, sy, sr, 0, Math.PI * 2);
      octx.fill();
    }

    // 5. 全天区均匀静态深空场星（确保边缘与暗部也不空旷）
    const fieldStarCount = Math.round(920 * Math.max(1, areaRatio));
    for (let i = 0; i < fieldStarCount; i++) {
      const sx = rand() * totalWidth;
      const sy = rand() * totalHeight;
      const magRoll = rand();
      const sr = magRoll < 0.08 ? 1.35 + rand() * 0.55 : magRoll < 0.38 ? 0.8 + rand() * 0.45 : 0.42 + rand() * 0.35;
      const sa = magRoll < 0.08 ? 0.68 + rand() * 0.26 : 0.24 + rand() * 0.42;
      const hue = rand() < 0.18 ? 42 : 208 + Math.round(rand() * 20);
      octx.fillStyle = `hsla(${hue}, 58%, 92%, ${sa.toFixed(3)})`;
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
   * 统一基于视星等 (mag) 与光谱色库 (spectral) 绘制星体节点
   */
  drawStarNode(targetCtx, x, y, { mag = 2, spectral = 'rigel', boost = 0, now = 0, unlocked = true, isHighlighted = false } = {}) {
    const profile = this.lib.getMagnitudeProfile(mag);
    const palette = this.lib.getSpectral(spectral);
    const dimFactor = unlocked ? 1.0 : 0.34;
    const breathe = Math.sin(now * 0.0028 + x * 0.05) * (isHighlighted ? 0.42 : 0.24);
    const r = (profile.radius + breathe + boost * 1.35 + (isHighlighted ? 0.65 : 0)) * (unlocked ? 1 : 0.78);
    const outerHaloR = r * (profile.haloMult + boost * 2.4 + (isHighlighted ? 1.4 : 0));

    targetCtx.save();
    targetCtx.globalAlpha = dimFactor;
    targetCtx.globalCompositeOperation = 'lighter';

    const haloGrad = targetCtx.createRadialGradient(x, y, 0, x, y, outerHaloR);
    haloGrad.addColorStop(0, palette.core);
    haloGrad.addColorStop(0.16, palette.inner);
    haloGrad.addColorStop(0.38, `hsla(${palette.midHue}, ${palette.midSat}%, ${palette.midLight}%, ${(0.36 + boost * 0.22).toFixed(3)})`);
    haloGrad.addColorStop(0.68, `hsla(${palette.outerHue}, 76%, 52%, ${(0.12 + boost * 0.1).toFixed(3)})`);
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

  renderSceneToContext(targetCtx, viewW, viewH, now, options = {}) {
    const isLens = Boolean(options.isLens);
    const chartId = options.chartId || this.activeChartId;
    const chart = this.lib.getChart(chartId) || this.getActiveChart();
    const dims = this.getChartDimensions(chartId);
    const scrollX = options.overrideScrollX !== undefined ? options.overrideScrollX : this.currentScrollX;
    const scrollY = options.overrideScrollY !== undefined ? options.overrideScrollY : this.currentScrollY;
    const renderPlanet = options.renderPlanet !== undefined ? options.renderPlanet : chart.showPlanet;

    targetCtx.clearRect(0, 0, viewW, viewH);

    // 1. 绘制预烘焙的银河、天鹅座裂谷与密集非呼吸静态背景星
    const bmp = this.ensureChartBitmap(chartId);
    if (bmp) {
      targetCtx.drawImage(
        bmp.canvas,
        -scrollX * 0.86,
        -scrollY * 0.86,
        bmp.width,
        bmp.height
      );
    }

    // 2. 绘制仅背景的纯白呼吸星 (frost)
    const hoverRadius = 80;
    this.breathingStars.forEach((s) => {
      const sx = s.rx * dims.totalW - scrollX * s.parallax;
      const sy = s.ry * dims.totalH - scrollY * s.parallax;
      if (sx < -20 || sx > viewW + 20 || sy < -20 || sy > viewH + 20) return;

      const wave = Math.sin(now * 0.0022 * s.speed + s.phase) * 0.18 +
                   Math.cos(now * 0.0011 * s.speed - s.phase) * 0.09;
      let alpha = Math.max(0.1, Math.min(1, s.baseAlpha + wave));
      let radius = s.r;
      let proximityBoost = 0;

      if (!isLens && this.pointerPos.active) {
        const dist = Math.hypot(sx - this.pointerPos.x, sy - this.pointerPos.y);
        if (dist < hoverRadius) {
          proximityBoost = Math.pow(1 - dist / hoverRadius, 1.5);
          alpha = Math.min(1, alpha + proximityBoost * 0.58);
          radius = s.r * (1 + proximityBoost * 1.05);
        }
      }

      if (proximityBoost > 0.12 || s.isBright) {
        const glowR = radius * (3.4 + proximityBoost * 2.8);
        const sg = targetCtx.createRadialGradient(sx, sy, 0, sx, sy, glowR);
        sg.addColorStop(0, `hsla(210, 28%, 99%, ${(alpha * 0.88).toFixed(3)})`);
        sg.addColorStop(0.42, `hsla(212, 32%, 86%, ${(alpha * 0.28).toFixed(3)})`);
        sg.addColorStop(1, 'transparent');
        targetCtx.fillStyle = sg;
        targetCtx.beginPath();
        targetCtx.arc(sx, sy, glowR, 0, Math.PI * 2);
        targetCtx.fill();
      }

      targetCtx.fillStyle = `hsla(210, 22%, 98%, ${alpha.toFixed(3)})`;
      targetCtx.beginPath();
      targetCtx.arc(sx, sy, radius, 0, Math.PI * 2);
      targetCtx.fill();
    });

    // 3. 次级小星群连线
    (chart.minorConstellations || []).forEach((group) => {
      targetCtx.save();
      targetCtx.strokeStyle = 'hsla(214, 58%, 76%, 0.20)';
      targetCtx.lineWidth = 0.85;
      targetCtx.setLineDash([2.2, 3.2]);
      targetCtx.beginPath();
      group.lines.forEach(([i0, i1]) => {
        const p0 = group.points[i0];
        const p1 = group.points[i1];
        targetCtx.moveTo(p0.rx * dims.totalW - scrollX * 0.9, p0.ry * dims.totalH - scrollY * 0.9);
        targetCtx.lineTo(p1.rx * dims.totalW - scrollX * 0.9, p1.ry * dims.totalH - scrollY * 0.9);
      });
      targetCtx.stroke();
      targetCtx.restore();

      group.points.forEach((pt) => {
        const px = pt.rx * dims.totalW - scrollX * 0.9;
        const py = pt.ry * dims.totalH - scrollY * 0.9;
        if (px < -20 || px > viewW + 20 || py < -20 || py > viewH + 20) return;
        if (pt.bright) {
          this.drawStarNode(targetCtx, px, py, { mag: 3, spectral: 'frost', now });
        } else {
          targetCtx.fillStyle = 'hsla(210, 42%, 94%, 0.84)';
          targetCtx.beginPath();
          targetCtx.arc(px, py, pt.r * 0.85, 0, Math.PI * 2);
          targetCtx.fill();
        }
      });
    });

    // 4. 星表主星与星座/任务星轨连线
    const starMap = {};
    chart.stars.forEach((st) => {
      const sx = st.rx * dims.totalW - scrollX;
      const sy = st.ry * dims.totalH - scrollY;
      if (!isLens) {
        let targetHover = 0;
        if (this.pointerPos.active) {
          const dist = Math.hypot(sx - this.pointerPos.x, sy - this.pointerPos.y);
          if (dist < 95) targetHover = Math.pow(1 - dist / 95, 1.4);
        }
        st.hoverLevel += (targetHover - st.hoverLevel) * 0.16;
      }
      starMap[st.id] = { ...st, sx, sy };
    });

    targetCtx.save();
    targetCtx.strokeStyle = isLens ? 'hsla(194, 82%, 86%, 0.52)' : 'hsla(210, 68%, 82%, 0.32)';
    targetCtx.lineWidth = 0.95;
    targetCtx.setLineDash([3, 3.8]);
    targetCtx.beginPath();
    (chart.edges || []).forEach(([idA, idB]) => {
      const a = starMap[idA];
      const b = starMap[idB];
      if (!a || !b) return;
      targetCtx.moveTo(a.sx, a.sy);
      targetCtx.lineTo(b.sx, b.sy);
    });
    targetCtx.stroke();
    targetCtx.restore();

    Object.values(starMap).forEach((st) => {
      if (st.sx < -60 || st.sx > viewW + 60 || st.sy < -40 || st.sy > viewH + 40) return;
      const isHighlighted = options.highlightStarId && options.highlightStarId === st.id;
      this.drawStarNode(targetCtx, st.sx, st.sy, {
        mag: st.mag,
        spectral: st.spectral,
        boost: st.hoverLevel,
        now,
        unlocked: st.unlocked !== false,
        isHighlighted
      });

      const profile = this.lib.getMagnitudeProfile(st.mag);
      if (!profile.showLabel && !isHighlighted) return;

      const palette = this.lib.getSpectral(st.spectral);
      const lx = st.sx + (st.labelOffset ? st.labelOffset.x : 15);
      const ly = st.sy + (st.labelOffset ? st.labelOffset.y : -6);

      targetCtx.save();
      targetCtx.globalAlpha = st.unlocked !== false ? 1 : 0.45;
      targetCtx.font = profile.labelFont;
      targetCtx.fillStyle = palette.labelColor;
      targetCtx.shadowColor = 'hsla(232, 90%, 3%, 0.92)';
      targetCtx.shadowBlur = 4;
      targetCtx.fillText(st.name, lx, ly);

      targetCtx.font = '400 8px "JetBrains Mono", Consolas, monospace';
      targetCtx.fillStyle = 'hsla(214, 42%, 76%, 0.64)';
      if (st.ra) targetCtx.fillText(st.ra, lx, ly + 12);
      if (st.dec) targetCtx.fillText(st.dec, lx, ly + 22);
      targetCtx.restore();
    });

    // 5. 星象脉冲波
    this.pulseWaves.forEach((pw) => {
      const easeOut = 1 - Math.pow(1 - pw.progress, 3);
      const alpha = (1 - pw.progress) * 0.62;
      Object.values(starMap).forEach((st) => {
        if (st.mag > 1 || st.unlocked === false) return;
        if (st.sx < -30 || st.sx > viewW + 30 || st.sy < -30 || st.sy > viewH + 30) return;
        const palette = this.lib.getSpectral(st.spectral);
        targetCtx.save();
        targetCtx.strokeStyle = `hsla(${palette.midHue}, 90%, 90%, ${alpha.toFixed(3)})`;
        targetCtx.lineWidth = 1.25;
        targetCtx.beginPath();
        targetCtx.arc(st.sx, st.sy, 5 + easeOut * 42, 0, Math.PI * 2);
        targetCtx.stroke();
        targetCtx.restore();
      });
    });

    // 6. 流星
    this.meteors.forEach((m) => {
      if (m.delay > 0) return;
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

      const headGlow = targetCtx.createRadialGradient(headX, headY, 0, headX, headY, m.isSpecial ? 12 : 8.5);
      headGlow.addColorStop(0, `hsla(196, 100%, 98%, ${curAlpha})`);
      headGlow.addColorStop(0.4, `hsla(204, 95%, 82%, ${curAlpha * 0.52})`);
      headGlow.addColorStop(1, 'transparent');
      targetCtx.fillStyle = headGlow;
      targetCtx.beginPath();
      targetCtx.arc(headX, headY, m.isSpecial ? 12 : 8.5, 0, Math.PI * 2);
      targetCtx.fill();
      targetCtx.restore();
    });

    // 7. 边缘行星与卫星（默认 1:1 透视模式同步渲染，杜绝视觉断层）
    if (renderPlanet && this.planetBitmap) {
      const pr = this.planetBitmap.radius;
      const px = this.cw * 1.03 - scrollX * 0.16;
      const py = this.ch * 0.49 - scrollY * 0.22;

      const mx = px - pr * 0.90;
      const my = py - pr * 0.44;
      const mr = Math.max(12, this.cw * 0.036);
      const moonGrad = targetCtx.createRadialGradient(mx - mr * 0.38, my - mr * 0.35, mr * 0.08, mx, my, mr);
      moonGrad.addColorStop(0, 'hsl(216, 38%, 32%)');
      moonGrad.addColorStop(0.48, 'hsl(224, 46%, 12%)');
      moonGrad.addColorStop(1, 'hsl(232, 58%, 3.5%)');
      targetCtx.fillStyle = moonGrad;
      targetCtx.beginPath();
      targetCtx.arc(mx, my, mr, 0, Math.PI * 2);
      targetCtx.fill();

      targetCtx.strokeStyle = 'hsla(196, 82%, 82%, 0.55)';
      targetCtx.lineWidth = 1.0;
      targetCtx.beginPath();
      targetCtx.arc(mx, my, mr - 0.4, Math.PI * 0.72, Math.PI * 1.56);
      targetCtx.stroke();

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
      this.pointerPos.x = e.clientX - rect.left;
      this.pointerPos.y = e.clientY - rect.top;
      this.pointerPos.active = true;
      this.skyStage.setPointerCapture(e.pointerId);
    });

    this.skyStage.addEventListener('pointermove', (e) => {
      const rect = this.skyStage.getBoundingClientRect();
      this.pointerPos.x = e.clientX - rect.left;
      this.pointerPos.y = e.clientY - rect.top;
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
      if (e && this.skyStage.hasPointerCapture(e.pointerId)) {
        this.skyStage.releasePointerCapture(e.pointerId);
      }
      this.applyMomentumScroll(this.scrollVelocityX * 3.2, this.scrollVelocityY * 3.2);
    };

    this.skyStage.addEventListener('pointerup', endDrag);
    this.skyStage.addEventListener('pointercancel', endDrag);
  }

  update(dt, isObservationScrolling = false) {
    const activelyScrolling = this.isDraggingScroll || isObservationScrolling;
    const spring = activelyScrolling ? CONFIG.SKY.ACTIVE_SPRING : CONFIG.SKY.IDLE_SPRING;
    this.currentScrollX += (this.targetScrollX - this.currentScrollX) * spring;
    this.currentScrollY += (this.targetScrollY - this.currentScrollY) * spring;

    const dims = this.getChartDimensions(this.activeChartId);
    if (this.axisModeEl && this.declinationEl) {
      if (dims.axis === 'horizontal') {
        const raHrs = (18.0 + (this.currentScrollX / Math.max(1, dims.maxScrollX)) * 4.5).toFixed(1);
        this.axisModeEl.textContent = 'HORIZONTAL SCROLL';
        this.declinationEl.textContent = `RA ${raHrs}h`;
      } else if (dims.axis === 'both') {
        const raHrs = (18.0 + (this.currentScrollX / Math.max(1, dims.maxScrollX)) * 4.5).toFixed(1);
        const decDeg = (45.3 - (this.currentScrollY / Math.max(1, dims.maxScrollY)) * 38.5).toFixed(1);
        this.axisModeEl.textContent = 'FREE PAN';
        this.declinationEl.textContent = `RA ${raHrs}h · DEC ${decDeg >= 0 ? '+' : ''}${decDeg}°`;
      } else {
        const decDeg = (45.3 - (this.currentScrollY / Math.max(1, dims.maxScrollY)) * 38.5).toFixed(1);
        this.axisModeEl.textContent = 'VERTICAL SCROLL';
        this.declinationEl.textContent = `DEC ${decDeg >= 0 ? '+' : ''}${decDeg}°`;
      }
    }

    for (let i = this.meteors.length - 1; i >= 0; i--) {
      const m = this.meteors[i];
      if (m.delay > 0) {
        m.delay--;
        continue;
      }
      m.x += m.vx;
      m.y += m.vy;
      m.life++;
      if (m.life >= m.maxLife) {
        if (m.isSpecial) {
          this.meteors.splice(i, 1);
        } else {
          Object.assign(m, this.createMeteor({ delay: 60 + Math.floor(Math.random() * 110) }));
        }
      }
    }

    for (let i = this.pulseWaves.length - 1; i >= 0; i--) {
      this.pulseWaves[i].progress += dt * 1.1;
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
   模块 6：SettingsPluginController (望远镜目镜设置与里程碑插件编排控制器)
   ========================================================================= */
class SettingsPluginController {
  constructor({ app }) {
    this.app = app;
    this.backdrop = document.getElementById('settingsBackdrop');
    this.panel = document.getElementById('settingsPanel');
    this.closeBtn = document.getElementById('closeSettingsBtn');
    this.openBtns = [
      document.getElementById('glassSettingsTrigger'),
      document.getElementById('openSettingsToolbarBtn')
    ].filter(Boolean);

    this.modeButtons = document.querySelectorAll('#eyepieceModeOptions .settings-option-card');
    this.chartSelectorEl = document.getElementById('activeChartSelector');
    this.milestoneListEl = document.getElementById('milestonePluginList');
    this.addMilestoneBtn = document.getElementById('addMilestoneStarBtn');

    this.settings = {
      eyepieceMode: 'rear-sky', // 'rear-sky' | 'latest-milestone' | 'plugin-chart'
      pluginChartId: 'milestone-quest'
    };

    this.customStarCounter = 6;
    this.bindEvents();
    this.renderDynamicLists();
  }

  setOpen(open) {
    const isOpen = Boolean(open);
    this.backdrop.classList.toggle('open', isOpen);
    this.panel.classList.toggle('open', isOpen);
    this.panel.setAttribute('aria-hidden', String(!isOpen));
    if (isOpen) this.renderDynamicLists();
  }

  bindEvents() {
    this.openBtns.forEach((btn) => btn.addEventListener('click', () => this.setOpen(true)));
    if (this.closeBtn) this.closeBtn.addEventListener('click', () => this.setOpen(false));
    if (this.backdrop) this.backdrop.addEventListener('click', () => this.setOpen(false));

    this.modeButtons.forEach((btn) => {
      btn.addEventListener('click', () => {
        const mode = btn.dataset.eyepieceMode;
        if (!mode) return;
        this.settings.eyepieceMode = mode;
        this.modeButtons.forEach((b) => b.classList.toggle('active', b === btn));
        this.app.frostController.alignEyepieceToLatestMilestone();
      });
    });

    if (this.addMilestoneBtn) {
      this.addMilestoneBtn.addEventListener('click', () => {
        const chart = this.app.catalogLib.getChart(this.settings.pluginChartId);
        if (!chart) return;
        const idx = this.customStarCounter++;
        const spectralCycle = ['champagne', 'aurora', 'amber', 'rose', 'rigel'];
        const prevStar = chart.stars[chart.stars.length - 1];
        const newId = `ms-custom-${idx}`;
        const newRx = Math.min(0.95, 0.16 + ((idx - 1) % 6) * 0.15);
        const newRy = 0.25 + ((idx % 3) * 0.08);

        chart.stars.push({
          id: newId,
          name: `M${idx} · 新里程碑`,
          ra: `EPOCH 0${idx}`,
          dec: 'MAG 1.0',
          rx: newRx,
          ry: newRy,
          mag: 1,
          spectral: spectralCycle[idx % spectralCycle.length],
          unlocked: true,
          unlockedAt: Date.now(),
          milestoneTitle: `自定义里程碑任务 #${idx}`,
          labelOffset: { x: 14, y: -8 },
          hoverLevel: 0
        });
        if (prevStar) {
          chart.edges.push([prevStar.id, newId]);
        }
        this.app.frostController.alignEyepieceToLatestMilestone();
        this.app.starfield.triggerPulseWave();
        this.renderDynamicLists();
      });
    }
  }

  renderDynamicLists() {
    // 1. 渲染主星图切换列表
    if (this.chartSelectorEl) {
      this.chartSelectorEl.innerHTML = '';
      this.app.catalogLib.listCharts().forEach((chart) => {
        const btn = document.createElement('button');
        btn.type = 'button';
        btn.className = `chart-pill-btn${this.app.starfield.activeChartId === chart.id ? ' active' : ''}`;
        const axisLabel = chart.scrollAxis === 'horizontal' ? 'HORIZONTAL' : chart.scrollAxis === 'both' ? 'FREE 2D' : 'VERTICAL';
        btn.innerHTML = `<strong>${chart.name}</strong><small>${axisLabel} // ${chart.stars.length} STARS</small>`;
        btn.addEventListener('click', () => {
          this.app.starfield.setActiveChart(chart.id);
          const titleEl = document.getElementById('activeHeaderTitle');
          const codeEl = document.getElementById('activeHeaderCode');
          if (titleEl) titleEl.textContent = chart.name;
          if (codeEl) codeEl.textContent = chart.code;
          this.renderDynamicLists();
        });
        this.chartSelectorEl.appendChild(btn);
      });
    }

    // 2. 渲染里程碑任务插件星点列表（直接复用 CSS .stellar-node 库渲染星点）
    if (this.milestoneListEl) {
      this.milestoneListEl.innerHTML = '';
      const chart = this.app.catalogLib.getChart(this.settings.pluginChartId);
      if (!chart) return;
      const latestInfo = this.app.starfield.getLatestUnlockedStar(this.settings.pluginChartId);
      const latestId = latestInfo ? latestInfo.star.id : null;

      chart.stars.forEach((st) => {
        const isLatest = st.id === latestId && st.unlocked !== false;
        const row = document.createElement('div');
        row.className = 'milestone-item-row';

        const left = document.createElement('div');
        left.className = 'milestone-item-left';
        const node = this.app.catalogLib.createDomStarNode({
          mag: st.mag,
          spectral: st.spectral,
          state: st.unlocked === false ? 'locked' : isLatest ? 'latest' : 'unlocked'
        });

        const info = document.createElement('div');
        info.className = 'milestone-item-info';
        info.innerHTML = `<strong>${st.name}</strong><small>${st.milestoneTitle || st.ra} · MAG ${st.mag}</small>`;
        left.appendChild(node);
        left.appendChild(info);

        const toggleBtn = document.createElement('button');
        toggleBtn.type = 'button';
        toggleBtn.className = `milestone-toggle-btn${isLatest ? ' latest' : st.unlocked !== false ? ' unlocked' : ''}`;
        toggleBtn.textContent = isLatest ? '✦ 最新解锁' : st.unlocked !== false ? '已解锁' : '点击解锁';
        toggleBtn.addEventListener('click', () => {
          if (st.unlocked === false) {
            st.unlocked = true;
            st.unlockedAt = Date.now();
          } else if (!isLatest) {
            // 点击已解锁的非最新星，将其设为最新解锁焦点
            st.unlockedAt = Date.now();
          } else {
            st.unlocked = false;
            st.unlockedAt = 0;
          }
          this.app.frostController.alignEyepieceToLatestMilestone();
          this.app.starfield.triggerPulseWave();
          this.renderDynamicLists();
        });

        row.appendChild(left);
        row.appendChild(toggleBtn);
        this.milestoneListEl.appendChild(row);
      });
    }
  }
}

/* =========================================================================
   模块 7：PlanetariumApp (顶层协调器与主渲染循环)
   ========================================================================= */
class PlanetariumApp {
  constructor() {
    this.ticketShell = document.getElementById('ticketShell');
    this.demoButtons = document.querySelectorAll('.state-demo-toolbar .demo-btn[data-state]');
    this.triggerMeteorBtn = document.getElementById('triggerMeteorBtn');
    this.lensLockBtn = document.getElementById('lensLockBtn');

    // 0. 初始化天文星等/光谱色库并注册内置星图与示例插件
    this.catalogLib = new StellarCatalogLib();
    registerBuiltInCharts(this.catalogLib);
    window.StellarLib = this.catalogLib;

    // 1. 初始化几何描边与齿孔渲染器
    this.geometry = new TicketGeometryRenderer(
      this.ticketShell,
      document.getElementById('ticketOuterBorderSvg'),
      document.getElementById('ticketStubDrawer'),
      document.getElementById('stubPerforationSvg')
    );

    // 2. 初始化可扩展双向星图引擎
    this.starfield = new StarfieldEngine({
      skyStage: document.getElementById('skyScrollStage'),
      skyCanvas: document.getElementById('starfieldCanvas'),
      scrollAxisModeLabel: document.getElementById('scrollAxisModeLabel'),
      scrollDeclinationText: document.getElementById('scrollDeclinationText'),
      catalogLib: this.catalogLib
    });

    // 3. 初始化设置与插件编排控制器
    this.settingsController = new SettingsPluginController({ app: this });

    // 4. 初始化望远镜目镜擦雾控制器
    this.frostController = new FrostObservationController({
      ticketShell: this.ticketShell,
      glassSheetWrapper: document.getElementById('glassSheetWrapper'),
      frostWipeStage: document.getElementById('frostWipeStage'),
      wipedApertureCanvas: document.getElementById('wipedApertureCanvas'),
      glassContentSlot: document.getElementById('glassContentSlot'),
      scrollAxisHint: document.getElementById('scrollAxisHint'),
      starfieldEngine: this.starfield,
      getSettingsFn: () => this.settingsController.settings
    });

    // 5. 初始化左侧副票抽屉控制器
    this.stubController = new StubDrawerController({
      stubDrawer: document.getElementById('ticketStubDrawer'),
      stubBackdrop: document.getElementById('stubBackdrop'),
      leftEdgeSwipeZone: document.getElementById('leftEdgeSwipeZone'),
      geometryRenderer: this.geometry,
      onNavigate: ({ chartId, scrollX, scrollY }) => {
        if (chartId && chartId !== this.starfield.activeChartId) {
          this.starfield.setActiveChart(chartId, { scrollX, scrollY });
          this.settingsController.renderDynamicLists();
        } else {
          this.starfield.scrollToNormalized({ x: scrollX, y: scrollY, withPulse: true });
        }
      },
      onStateChange: () => this.syncDemoToolbar()
    });

    // 6. 初始化毛玻璃提拉控制器
    this.glassController = new GlassSheetController({
      glassSheetWrapper: document.getElementById('glassSheetWrapper'),
      glassPullHandle: document.getElementById('glassPullHandle'),
      glassContentSlot: document.getElementById('glassContentSlot'),
      toggleTestContentBtn: document.getElementById('toggleTestContentBtn'),
      geometryRenderer: this.geometry,
      isWindowLockedFn: () => this.frostController.isLocked(),
      onRatioChange: () => this.syncDemoToolbar()
    });

    this.lastTime = performance.now();
    this.bindGlobalEvents();
    this.boot();
  }

  syncDemoToolbar() {
    let currentKey = 'half';
    if (this.stubController.isOpen) {
      currentKey = 'stub';
    } else if (this.glassController.currentRatio >= 70) {
      currentKey = 'full';
    }
    this.demoButtons.forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.state === currentKey);
    });
  }

  bindGlobalEvents() {
    this.demoButtons.forEach((btn) => {
      btn.addEventListener('click', () => {
        const st = btn.dataset.state;
        if (st === 'half') {
          this.stubController.setOpen(false);
          this.glassController.applyRatio(CONFIG.GLASS.RATIO_HALF);
        } else if (st === 'full') {
          this.stubController.setOpen(false);
          this.glassController.applyRatio(CONFIG.GLASS.RATIO_FULL);
        } else if (st === 'stub') {
          this.stubController.setOpen(true);
        }
      });
    });

    if (this.triggerMeteorBtn) {
      this.triggerMeteorBtn.addEventListener('click', () => this.starfield.triggerCelestialPulse());
    }

    if (this.lensLockBtn) {
      this.lensLockBtn.addEventListener('click', () => {
        const dims = this.starfield.getChartDimensions();
        if (dims.axis === 'horizontal') {
          this.starfield.scrollToNormalized({ x: 0.35, withPulse: false });
        } else {
          this.starfield.scrollToNormalized({ y: 0.24, withPulse: false });
        }
        this.starfield.triggerCelestialPulse();
      });
    }

    // 鼠标滚轮自动适配当前星图的滑动方向（竖直或水平）
    this.ticketShell.addEventListener('wheel', (e) => {
      if (this.settingsController.panel.classList.contains('open')) return;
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
    }, { passive: false });

    const resizeObserver = new ResizeObserver(() => {
      this.geometry.update(false);
      this.starfield.initScene((dpr) => this.frostController.allocateBuffers(dpr));
    });
    resizeObserver.observe(this.ticketShell);
  }

  boot() {
    this.geometry.update(true);
    this.starfield.initScene((dpr) => this.frostController.allocateBuffers(dpr));
    this.glassController.applyRatio(CONFIG.GLASS.RATIO_HALF);
    requestAnimationFrame((now) => this.tick(now));
  }

  tick(now) {
    const dt = Math.min(0.05, (now - this.lastTime) * 0.001);
    const dtMs = dt * 1000;
    this.lastTime = now;

    this.starfield.update(dt, this.frostController.state.isScrollingSky);
    this.frostController.update(dt, dtMs);

    this.starfield.renderMainSky(now);
    this.frostController.render(now);

    requestAnimationFrame((nextNow) => this.tick(nextNow));
  }
}

document.addEventListener('DOMContentLoaded', () => {
  window.planetariumApp = new PlanetariumApp();
});