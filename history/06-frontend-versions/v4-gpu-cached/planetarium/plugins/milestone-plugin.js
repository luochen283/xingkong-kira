/**
 * NATIONAL PLANETARIUM — Standalone Plugin: Milestone Quest Star Chart
 * 独立抽离的「里程碑任务星图」插件模块（不再耦合于主页面代码中）
 *
 * 使用方式：
 *   在加载主程序 app.js 后按需引入本插件脚本，并调用：
 *   window.MilestoneStarPlugin.mount(window.planetariumApp);
 */
(function (global) {
  'use strict';

  const MILESTONE_CHART_MANIFEST = {
    id: 'milestone-quest',
    name: '里程碑任务星图',
    code: 'PLUGIN // HORIZONTAL QUEST',
    scrollAxis: 'horizontal',
    extent: { widthFactor: 2.35, heightFactor: 1.0 },
    showPlanet: false,
    theme: {
      seed: 20261121,
      riftStrength: 0.58,
      riftAngle: 'horizontal-band'
    },
    stellarGroups: [
      {
        id: 'ms-group-origin',
        cx: 0.22,
        cy: 0.31,
        rxSpread: 0.14,
        rySpread: 0.14,
        starCount: 240,
        nebulae: [
          { dx: -0.03, dy: 0.04, rad: 64, hue: 204, sat: 70, light: 54, alpha: 0.22 },
          { dx: 0.06, dy: -0.03, rad: 52, hue: 38, sat: 58, light: 48, alpha: 0.16 }
        ]
      },
      {
        id: 'ms-group-core',
        cx: 0.54,
        cy: 0.33,
        rxSpread: 0.15,
        rySpread: 0.15,
        starCount: 260,
        nebulae: [
          { dx: -0.02, dy: 0.02, rad: 72, hue: 38, sat: 62, light: 50, alpha: 0.20 },
          { dx: 0.08, dy: 0.03, rad: 60, hue: 192, sat: 76, light: 54, alpha: 0.20 }
        ]
      },
      {
        id: 'ms-group-apex',
        cx: 0.84,
        cy: 0.32,
        rxSpread: 0.13,
        rySpread: 0.14,
        starCount: 220,
        nebulae: [
          { dx: 0.02, dy: 0.01, rad: 64, hue: 340, sat: 58, light: 48, alpha: 0.22 }
        ]
      }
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
  };

  class MilestoneStarPlugin {
    constructor() {
      this.id = 'milestone_quest';
      this.chartId = MILESTONE_CHART_MANIFEST.id;
      this.app = null;
      this.customStarCounter = 6;
      this.lensMode = 'plugin-chart'; // 'plugin-chart' | 'latest-milestone' | 'rear-sky'
      this.pluginScroll = { x: 0, y: 0, targetX: 0, targetY: 0 };
    }

    mount(planetariumApp) {
      if (!planetariumApp || !planetariumApp.catalogLib) {
        throw new Error('[MilestoneStarPlugin] Requires initialized PlanetariumApp instance.');
      }
      this.app = planetariumApp;
      this.app.catalogLib.registerChart(structuredClone
        ? structuredClone(MILESTONE_CHART_MANIFEST)
        : JSON.parse(JSON.stringify(MILESTONE_CHART_MANIFEST)));

      this.app.starfield.ensureChartBitmap(this.chartId);
      this.alignToLatestUnlocked();
      return this;
    }

    getChart() {
      return this.app ? this.app.catalogLib.getChart(this.chartId) : null;
    }

    getLatestUnlockedStar() {
      const chart = this.getChart();
      if (!chart) return null;
      const unlocked = chart.stars.filter((s) => s.unlocked !== false);
      if (unlocked.length === 0) return null;
      unlocked.sort((a, b) => (b.unlockedAt || 0) - (a.unlockedAt || 0));
      return unlocked[0];
    }

    alignToLatestUnlocked(winW = 310, winH = 126) {
      const latest = this.getLatestUnlockedStar();
      if (!latest || !this.app) return;
      const dims = this.app.starfield.getChartDimensions(this.chartId);
      const starAbsX = latest.rx * dims.totalW;
      const starAbsY = latest.ry * dims.totalH;
      const maxX = Math.max(0, dims.totalW - winW);
      const maxY = Math.max(0, dims.totalH - winH);
      this.pluginScroll.targetX = Math.max(0, Math.min(maxX, starAbsX - winW * 0.5));
      this.pluginScroll.targetY = Math.max(0, Math.min(maxY, starAbsY - winH * 0.5));
      this.pluginScroll.x = this.pluginScroll.targetX;
      this.pluginScroll.y = this.pluginScroll.targetY;
    }

    toggleStarUnlock(starId) {
      const chart = this.getChart();
      if (!chart) return null;
      const latest = this.getLatestUnlockedStar();
      const st = chart.stars.find((s) => s.id === starId);
      if (!st) return null;

      const isLatest = latest && latest.id === st.id && st.unlocked !== false;
      if (st.unlocked === false) {
        st.unlocked = true;
        st.unlockedAt = Date.now();
      } else if (!isLatest) {
        st.unlockedAt = Date.now();
      } else {
        st.unlocked = false;
        st.unlockedAt = 0;
      }
      this.alignToLatestUnlocked();
      if (this.app) this.app.starfield.triggerPulseWave();
      return st;
    }

    addMilestoneStar({ name, title, mag = 1, spectral } = {}) {
      const chart = this.getChart();
      if (!chart) return null;
      const idx = this.customStarCounter++;
      const spectralCycle = ['champagne', 'aurora', 'amber', 'rose', 'rigel'];
      const prevStar = chart.stars[chart.stars.length - 1];
      const newId = `ms-custom-${idx}`;
      const newRx = Math.min(0.95, 0.16 + ((idx - 1) % 6) * 0.15);
      const newRy = 0.25 + ((idx % 3) * 0.08);

      const star = {
        id: newId,
        name: name || `M${idx} · 新里程碑`,
        ra: `EPOCH 0${idx}`,
        dec: `MAG ${Number(mag).toFixed(1)}`,
        rx: newRx,
        ry: newRy,
        mag,
        spectral: spectral || spectralCycle[idx % spectralCycle.length],
        unlocked: true,
        unlockedAt: Date.now(),
        milestoneTitle: title || `自定义里程碑任务 #${idx}`,
        labelOffset: { x: 14, y: -8 },
        hoverLevel: 0
      };
      chart.stars.push(star);
      if (prevStar) {
        chart.edges.push([prevStar.id, newId]);
      }
      this.alignToLatestUnlocked();
      if (this.app) this.app.starfield.triggerPulseWave();
      return star;
    }

    activateOnMainCanvas() {
      if (!this.app) return;
      this.app.starfield.setActiveChart(this.chartId, { scrollX: 0.28 });
    }
  }

  global.MilestoneStarPlugin = new MilestoneStarPlugin();
})(window);
