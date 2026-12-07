/**
 * Planetarium Sky — 壳层桥接与联票常用设置控制器 (`v0.5.2-m4`)
 *
 * 核心设计准则：
 * 1. 前端票面视觉样式固定不变，主票面不注入任何悬浮设置按钮。
 * 2. 所有文案统一采用「标准名称 + 功能简介」形式，不使用晦涩工程黑话或中二命名。
 * 3. 设置分层收纳：
 *    - 普通用户常用设置（画面质量、省电与纸纹开关、清理缓存、数据备份）直接放在联票「系统设置」内；
 *    - 普通用户平时用不到的高级/安全/诊断项统一收口至「隐私与高级设置」入口，点击跳转到独立的隐私页。
 * 4. 侧边副券插件规范：每个业务插件独立占据一个一级项，含子选项时原位折叠展开，并按内容性质分流至主票或联票。
 */
(function (global) {
  'use strict';

  let latestKernel = { milestone: 'M6', renderQualityMode: 'ultra', plugins: [] };
  let committedRenderTier = 'ultra';
  let pendingRenderTier = null;
  let renderTierApplyTimer = null;
  let lastMountedSignature = '';
  let settingsDomRefs = null;
  let cachePurgeFeedbackTimer = null;
  let easterEggMeteorCount = 0;
  let selectedMainTicket = null;
  let selectedSubTicket = null;
  let renderedSubTicket = null;
  let suppressSubClose = false;
  let subMeasureTimer = null;
  let appliedMainTicketKey = '';

  const TIER_ORDER = ['fluent', 'ultra', 'extreme'];
  const TIER_LABELS = {
    fluent: '省电',
    ultra: '标准',
    extreme: '超清'
  };

  function normalizeTier(mode) {
    if (mode === 'fluent') return 'fluent';
    if (mode === 'extreme') return 'extreme';
    return 'ultra';
  }

  function injectHostStyles() {
    if (document.getElementById('mk-host-bridge-styles')) return;
    const style = document.createElement('style');
    style.id = 'mk-host-bridge-styles';
    style.textContent = `
      .st-main-body-slot {
        overflow-y: auto !important;
        padding: 10px 14px 18px !important;
        scrollbar-width: thin;
      }
      .mk-settings-scroll {
        display: flex;
        flex-direction: column;
        gap: 12px;
        width: 100%;
        color: hsla(212, 42%, 92%, 0.96);
        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      }
      .mk-cat-card {
        background: hsla(221, 36%, 9.5%, 0.84);
        border: 1px solid hsla(212, 42%, 64%, 0.20);
        border-radius: 12px;
        padding: 4px 14px;
        box-shadow: inset 0 1px 0 hsla(195, 76%, 88%, 0.08);
      }
      .mk-cat-header {
        display: flex;
        align-items: center;
        gap: 8px;
        padding: 11px 0 9px;
        border-bottom: 1px solid hsla(214, 34%, 58%, 0.16);
      }
      .mk-cat-icon {
        width: 17px;
        height: 17px;
        color: hsla(193, 86%, 78%, 0.92);
        display: inline-flex;
        align-items: center;
        justify-content: center;
        flex-shrink: 0;
      }
      .mk-cat-icon svg {
        width: 17px;
        height: 17px;
      }
      .mk-cat-title {
        font-size: 13.5px;
        font-weight: 600;
        letter-spacing: 0.03em;
        color: hsla(210, 48%, 95%, 0.98);
      }
      .mk-opt-row {
        display: flex;
        align-items: center;
        justify-content: space-between;
        gap: 12px;
        min-height: 46px;
        padding: 9px 0;
        border-bottom: 1px solid hsla(214, 32%, 56%, 0.13);
      }
      .mk-opt-row:last-child {
        border-bottom: none;
      }
      .mk-opt-row.clickable {
        cursor: pointer;
        user-select: none;
      }
      .mk-opt-row.clickable:active {
        opacity: 0.76;
      }
      .mk-opt-left {
        display: flex;
        flex-direction: column;
        gap: 2px;
        min-width: 0;
        flex: 1;
      }
      .mk-opt-label {
        font-size: 13px;
        font-weight: 450;
        color: hsla(212, 36%, 91%, 0.95);
        line-height: 1.32;
      }
      .mk-opt-caption {
        font-size: 10.5px;
        color: hsla(214, 26%, 67%, 0.86);
        line-height: 1.3;
      }
      .mk-opt-right {
        display: inline-flex;
        align-items: center;
        gap: 6px;
        flex-shrink: 0;
        font-size: 12px;
        color: hsla(196, 56%, 78%, 0.92);
      }
      .mk-opt-chevron {
        font-size: 14px;
        color: hsla(214, 30%, 66%, 0.82);
        line-height: 1;
      }
      .mk-switch {
        position: relative;
        width: 42px;
        height: 24px;
        border-radius: 999px;
        border: 1px solid hsla(214, 30%, 58%, 0.34);
        background: hsla(220, 26%, 20%, 0.92);
        padding: 0;
        cursor: pointer;
        transition: background 0.18s ease, border-color 0.18s ease;
        flex-shrink: 0;
      }
      .mk-switch::after {
        content: "";
        position: absolute;
        top: 2px;
        left: 2px;
        width: 18px;
        height: 18px;
        border-radius: 50%;
        background: hsla(210, 30%, 88%, 0.95);
        box-shadow: 0 1px 3px rgba(0, 0, 0, 0.45);
        transition: transform 0.18s cubic-bezier(0.22, 1, 0.36, 1), background 0.18s ease;
      }
      .mk-switch.on {
        background: hsla(193, 76%, 44%, 0.56);
        border-color: hsla(192, 88%, 74%, 0.72);
      }
      .mk-switch.on::after {
        transform: translateX(18px);
        background: #f4fbff;
      }
      .mk-tier-pills {
        display: grid;
        grid-template-columns: repeat(3, minmax(0, 1fr));
        gap: 6px;
        padding: 4px 0 10px;
        border-bottom: 1px solid hsla(214, 32%, 56%, 0.13);
      }
      .mk-tier-pill {
        padding: 7px 6px;
        border-radius: 8px;
        border: 1px solid hsla(214, 34%, 58%, 0.22);
        background: hsla(222, 34%, 7.5%, 0.72);
        color: hsla(212, 32%, 82%, 0.88);
        text-align: center;
        cursor: pointer;
        display: flex;
        flex-direction: column;
        gap: 2px;
      }
      .mk-tier-pill strong {
        font-size: 11.5px;
        font-weight: 600;
      }
      .mk-tier-pill small {
        font-size: 9.5px;
        color: hsla(214, 24%, 64%, 0.85);
      }
      .mk-tier-pill.active {
        border-color: hsla(192, 88%, 76%, 0.74);
        background: hsla(195, 72%, 22%, 0.36);
        color: hsla(192, 95%, 93%, 0.99);
      }
      .mk-tier-pill.active small {
        color: hsla(194, 72%, 82%, 0.92);
      }
      .mk-tier-confirm-btn {
        grid-column: 1 / -1;
        margin-top: 2px;
        padding: 7px 10px;
        border-radius: 8px;
        border: 1px solid hsla(214, 30%, 56%, 0.20);
        background: hsla(222, 28%, 12%, 0.62);
        color: hsla(214, 22%, 62%, 0.72);
        font-size: 11.5px;
        font-weight: 600;
        text-align: center;
        cursor: default;
        transition: background 0.15s ease, border-color 0.15s ease, color 0.15s ease;
      }
      .mk-tier-confirm-btn.ready {
        border-color: hsla(192, 88%, 74%, 0.76);
        background: hsla(194, 76%, 24%, 0.46);
        color: hsla(192, 96%, 94%, 0.99);
        cursor: pointer;
      }
      .mk-mini-btn {
        padding: 6px 12px;
        border-radius: 6px;
        border: 1px solid hsla(193, 78%, 72%, 0.42);
        background: hsla(196, 68%, 22%, 0.34);
        color: hsla(192, 90%, 90%, 0.96);
        font-size: 11.5px;
        cursor: pointer;
      }
      .mk-account-easter {
        display: flex;
        flex-direction: column;
        gap: 12px;
        padding: 4px 2px;
      }
      .mk-pass-card {
        position: relative;
        padding: 16px;
        border-radius: 12px;
        background: hsla(221, 36%, 9.5%, 0.86);
        border: 1px solid hsla(212, 42%, 64%, 0.22);
        display: flex;
        flex-direction: column;
        gap: 8px;
      }
      .mk-pass-badge {
        display: inline-flex;
        align-self: flex-start;
        padding: 2px 8px;
        border-radius: 999px;
        border: 1px solid hsla(192, 86%, 76%, 0.42);
        background: hsla(194, 72%, 22%, 0.30);
        font-size: 10px;
        color: hsla(192, 92%, 88%, 0.95);
      }
      .mk-pass-title {
        font-size: 15px;
        font-weight: 600;
        color: hsla(210, 50%, 96%, 0.98);
      }
      .mk-pass-desc {
        font-size: 12px;
        line-height: 1.58;
        color: hsla(212, 28%, 80%, 0.90);
      }
    `;
    document.head.appendChild(style);
  }

  function postToHost(payload) {
    const bridge = global.planetariumHost;
    if (bridge && typeof bridge.postMessage === 'function') {
      try {
        bridge.postMessage(JSON.stringify(payload));
        return true;
      } catch (_err) {
        return false;
      }
    }
    return false;
  }

  function openSettingsSubTicket() {
    const app = global.planetariumApp;
    if (!app || !app.subTicket) return;
    if (app.stubController && app.stubController.isOpen) {
      app.stubController.setOpen(false);
    }
    app.subTicket.open({
      id: 'settings',
      title: '系统设置',
      code: 'SETTINGS',
      subtitle: '常用显示、缓存与备份设置',
      serial: 'SETTINGS\nGENERAL'
    });
  }

  function applyRenderQualityChoice(mode, notifyHost) {
    const app = global.planetariumApp;
    const normalized = normalizeTier(mode);
    committedRenderTier = normalized;
    latestKernel.renderQualityMode = normalized;
    if (pendingRenderTier === normalized) {
      pendingRenderTier = null;
    }
    if (notifyHost) {
      pendingRenderTier = null;
      postToHost({ type: 'SET_RENDER_QUALITY', mode: normalized });
      refreshSettingsDom();
      if (renderTierApplyTimer) {
        clearTimeout(renderTierApplyTimer);
        renderTierApplyTimer = null;
      }
      const runTierSwitch = () => {
        renderTierApplyTimer = setTimeout(() => {
          renderTierApplyTimer = null;
          const liveApp = global.planetariumApp;
          if (
            liveApp &&
            typeof liveApp.setRenderTier === 'function' &&
            liveApp.getRenderTier() !== committedRenderTier
          ) {
            liveApp.setRenderTier(committedRenderTier);
          }
          refreshSettingsDom();
        }, 0);
      };
      if (typeof global.requestAnimationFrame === 'function') {
        global.requestAnimationFrame(runTierSwitch);
      } else {
        runTierSwitch();
      }
      return;
    }
    if (!renderTierApplyTimer && app && typeof app.setRenderTier === 'function' && app.getRenderTier() !== normalized) {
      app.setRenderTier(normalized);
    }
    refreshSettingsDom();
  }

  function createCategoryCard(svgMarkup, titleText) {
    const card = document.createElement('section');
    card.className = 'mk-cat-card';
    const head = document.createElement('div');
    head.className = 'mk-cat-header';
    const icon = document.createElement('span');
    icon.className = 'mk-cat-icon';
    icon.innerHTML = svgMarkup;
    const title = document.createElement('strong');
    title.className = 'mk-cat-title';
    title.textContent = titleText;
    head.appendChild(icon);
    head.appendChild(title);
    card.appendChild(head);
    return card;
  }

  function createActionRow({ label, caption, valueText, showChevron = true, onClick }) {
    const row = document.createElement('div');
    row.className = onClick ? 'mk-opt-row clickable' : 'mk-opt-row';
    if (onClick) {
      row.setAttribute('data-interactive', 'true');
      row.addEventListener('click', onClick);
    }
    const left = document.createElement('div');
    left.className = 'mk-opt-left';
    const lbl = document.createElement('span');
    lbl.className = 'mk-opt-label';
    lbl.textContent = label;
    left.appendChild(lbl);
    if (caption) {
      const cap = document.createElement('span');
      cap.className = 'mk-opt-caption';
      cap.textContent = caption;
      left.appendChild(cap);
    }

    const right = document.createElement('div');
    right.className = 'mk-opt-right';
    const val = document.createElement('span');
    val.textContent = valueText || '';
    right.appendChild(val);
    if (showChevron) {
      const chev = document.createElement('span');
      chev.className = 'mk-opt-chevron';
      chev.textContent = '›';
      right.appendChild(chev);
    }

    row.appendChild(left);
    row.appendChild(right);
    return { row, valNode: val, captionNode: left.querySelector('.mk-opt-caption') };
  }

  function createSwitchRow({ label, caption, initialOn, onToggle }) {
    const row = document.createElement('div');
    row.className = 'mk-opt-row';

    const left = document.createElement('div');
    left.className = 'mk-opt-left';
    const lbl = document.createElement('span');
    lbl.className = 'mk-opt-label';
    lbl.textContent = label;
    left.appendChild(lbl);
    if (caption) {
      const cap = document.createElement('span');
      cap.className = 'mk-opt-caption';
      cap.textContent = caption;
      left.appendChild(cap);
    }

    const sw = document.createElement('button');
    sw.type = 'button';
    sw.className = initialOn ? 'mk-switch on' : 'mk-switch';
    sw.setAttribute('role', 'switch');
    sw.setAttribute('aria-checked', String(Boolean(initialOn)));
    sw.setAttribute('data-interactive', 'true');

    const setVisual = (state) => {
      sw.classList.toggle('on', Boolean(state));
      sw.setAttribute('aria-checked', String(Boolean(state)));
    };

    sw.addEventListener('click', (e) => {
      e.stopPropagation();
      const next = !sw.classList.contains('on');
      setVisual(next);
      if (onToggle) onToggle(next, setVisual);
    });

    row.appendChild(left);
    row.appendChild(sw);
    return { row, switchBtn: sw, setVisual };
  }

  /* =========================================================================
     副券「用户账户」页：平实清晰的本地离线说明 + 轻巧流星彩蛋
     ========================================================================= */
  function buildAccountEasterEggDom(container) {
    container.innerHTML = '';
    const root = document.createElement('div');
    root.className = 'mk-account-easter';

    const passCard = document.createElement('div');
    passCard.className = 'mk-pass-card';

    const badge = document.createElement('span');
    badge.className = 'mk-pass-badge';
    badge.textContent = '离线模式';

    const title = document.createElement('div');
    title.className = 'mk-pass-title';
    title.textContent = '无需注册或登录账号';

    const desc = document.createElement('div');
    desc.className = 'mk-pass-desc';
    desc.textContent =
      '本应用完全在设备本地离线运行，不联网、不收集个人信息，无需登录账号即可使用全部功能。所有数据均加密存储在本地，更换设备时可通过备份文件迁移。';

    const meteorHint = document.createElement('div');
    meteorHint.style.cssText = 'font-size:11px;color:hsla(196,46%,78%,0.88);';
    meteorHint.textContent = '点击下方按钮可在背景星空中划过一颗流星。';

    const meteorBtn = document.createElement('button');
    meteorBtn.type = 'button';
    meteorBtn.className = 'mk-mini-btn';
    meteorBtn.setAttribute('data-interactive', 'true');
    meteorBtn.style.alignSelf = 'flex-start';
    meteorBtn.textContent = '划过一颗流星';
    meteorBtn.addEventListener('click', () => {
      easterEggMeteorCount += 1;
      meteorHint.textContent = `已在背景星空中触发 ${easterEggMeteorCount} 次流星效果。`;
      const app = global.planetariumApp;
      if (app && app.starfield && typeof app.starfield.triggerManualMeteor === 'function') {
        app.starfield.triggerManualMeteor();
      }
    });

    passCard.appendChild(badge);
    passCard.appendChild(title);
    passCard.appendChild(desc);
    passCard.appendChild(meteorHint);
    passCard.appendChild(meteorBtn);
    root.appendChild(passCard);

    const summaryCard = createCategoryCard(
      '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><circle cx="12" cy="12" r="8.5"/><path d="M9 12.2l2 2 4-4.2"/></svg>',
      '本地运行概览'
    );
    summaryCard.appendChild(createActionRow({
      label: '网络连接',
      caption: '应用无联网权限，所有功能均在本地完成',
      valueText: '纯离线',
      showChevron: false
    }).row);
    summaryCard.appendChild(createActionRow({
      label: '数据迁移',
      caption: '使用密码加密的备份文件在不同设备间导入导出',
      valueText: '本地备份',
      showChevron: false
    }).row);
    summaryCard.appendChild(createActionRow({
      label: '系统设置',
      caption: '前往调整画面质量、清理缓存或管理备份',
      valueText: '打开',
      showChevron: true,
      onClick: () => openSettingsSubTicket()
    }).row);

    root.appendChild(summaryCard);
    container.appendChild(root);
  }

  /* =========================================================================
     联票「系统设置」页（普通设置留在联票，高级与隐私设置统一跳转至隐私页）
     ========================================================================= */
  function buildSettingsDomOnce(container) {
    container.innerHTML = '';
    const wrap = document.createElement('div');
    wrap.className = 'mk-settings-scroll';
    const app = global.planetariumApp;

    // ── 分类 1：显示与缓存（普通用户日常高频设置） ─────────────────────────
    const displayCard = createCategoryCard(
      '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M12 3l2.2 4.8L19 10l-4.8 2.2L12 17l-2.2-4.8L5 10l4.8-2.2L12 3z"/></svg>',
      '显示与缓存'
    );

    let tierDrawerOpen = true;
    const tierHeader = createActionRow({
      label: '画面质量',
      caption: '调节星空渲染清晰度与耗电平衡',
      valueText: '标准',
      showChevron: true,
      onClick: () => {
        tierDrawerOpen = !tierDrawerOpen;
        tierPillsWrap.style.display = tierDrawerOpen ? 'grid' : 'none';
      }
    });
    displayCard.appendChild(tierHeader.row);

    const tierPillsWrap = document.createElement('div');
    tierPillsWrap.className = 'mk-tier-pills';
    tierPillsWrap.style.display = 'grid';

    const pillBtns = {};
    [
      { id: 'fluent', title: '省电', sub: '降低渲染功耗' },
      { id: 'ultra', title: '标准', sub: '默认清晰画质' },
      { id: 'extreme', title: '超清', sub: '2x光学图集锐化' }
    ].forEach((t) => {
      const btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'mk-tier-pill';
      btn.setAttribute('data-interactive', 'true');
      btn.innerHTML = `<strong>${t.title}</strong><small>${t.sub}</small>`;
      btn.addEventListener('click', () => {
        pendingRenderTier = t.id === committedRenderTier ? null : t.id;
        refreshSettingsDom();
      });
      pillBtns[t.id] = btn;
      tierPillsWrap.appendChild(btn);
    });
    const tierConfirmBtn = document.createElement('button');
    tierConfirmBtn.type = 'button';
    tierConfirmBtn.className = 'mk-tier-confirm-btn';
    tierConfirmBtn.setAttribute('data-interactive', 'true');
    tierConfirmBtn.disabled = true;
    tierConfirmBtn.textContent = '确认切换';
    tierConfirmBtn.addEventListener('click', () => {
      if (!pendingRenderTier || pendingRenderTier === committedRenderTier) return;
      applyRenderQualityChoice(pendingRenderTier, true);
    });
    tierPillsWrap.appendChild(tierConfirmBtn);
    displayCard.appendChild(tierPillsWrap);

    const idleSleepRow = createSwitchRow({
      label: '静止自动省电',
      caption: '无触摸操作时自动降低重绘频率以节省电量',
      initialOn: app && typeof app.getIdleSleepEnabled === 'function' ? app.getIdleSleepEnabled() : false,
      onToggle: (next) => {
        if (app && typeof app.setIdleSleepEnabled === 'function') {
          app.setIdleSleepEnabled(next);
        }
      }
    });
    displayCard.appendChild(idleSleepRow.row);

    const grainRow = createSwitchRow({
      label: '纸面纹理效果',
      caption: '显示票面细微纸张颗粒质感',
      initialOn: app && typeof app.getPaperGrainEnabled === 'function' ? app.getPaperGrainEnabled() : true,
      onToggle: (next) => {
        if (app && typeof app.setPaperGrainEnabled === 'function') {
          app.setPaperGrainEnabled(next);
        }
      }
    });
    displayCard.appendChild(grainRow.row);

    const cacheRow = createActionRow({
      label: '清理缓存',
      caption: '清理网页与图片临时缓存，不影响个人数据',
      valueText: '清理',
      showChevron: true,
      onClick: () => {
        if (app && typeof app.purgeTransientGpuCaches === 'function') {
          app.purgeTransientGpuCaches();
        }
        postToHost({ type: 'PURGE_SHELL_CACHE' });
        cacheRow.valNode.textContent = '已清理';
        if (cachePurgeFeedbackTimer) clearTimeout(cachePurgeFeedbackTimer);
        cachePurgeFeedbackTimer = setTimeout(() => refreshSettingsDom(), 1800);
      }
    });
    displayCard.appendChild(cacheRow.row);
    wrap.appendChild(displayCard);

    // ── 分类 1.5：窥探窗与观测交互（D3：保留雾面入场与擦雾窥探窗，支持设置页自定义） ──
    const peepholeCard = createCategoryCard(
      '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><circle cx="12" cy="12" r="3.2"/><path d="M2.5 12C4.6 7.4 8 5 12 5s7.4 2.4 9.5 7c-2.1 4.6-5.5 7-9.5 7s-7.4-2.4-9.5-7z"/></svg>',
      '窥探窗与观测'
    );
    const initialPeep = app && typeof app.getPeepholeConfig === 'function'
      ? app.getPeepholeConfig()
      : { enabled: true, stayMs: 8500 };

    const peepholeSwitchRow = createSwitchRow({
      label: '雾面擦拭窥探窗',
      caption: '在主票毛玻璃上横向擦拭开启局部深空观测窗',
      initialOn: initialPeep.enabled !== false,
      onToggle: (next) => {
        if (app && typeof app.setPeepholeConfig === 'function') {
          app.setPeepholeConfig({ enabled: next });
        }
        refreshSettingsDom();
      }
    });
    peepholeCard.appendChild(peepholeSwitchRow.row);

    const stayOptions = [5000, 8500, 15000];
    const formatStayLabel = (ms) => `${(Number(ms || 8500) / 1000).toFixed(ms % 1000 === 0 ? 0 : 1)} 秒`;
    const peepholeStayRow = createActionRow({
      label: '观测窗驻留时长',
      caption: '松手后雾气重新凝结前的清晰观测时间（点击循环切换）',
      valueText: formatStayLabel(initialPeep.stayMs),
      showChevron: true,
      onClick: () => {
        const cur = app && typeof app.getPeepholeConfig === 'function'
          ? app.getPeepholeConfig().stayMs
          : 8500;
        const idx = stayOptions.findIndex((v) => Math.abs(v - cur) < 400);
        const nextMs = stayOptions[(idx + 1) % stayOptions.length];
        if (app && typeof app.setPeepholeConfig === 'function') {
          app.setPeepholeConfig({ stayMs: nextMs });
        }
        refreshSettingsDom();
      }
    });
    peepholeCard.appendChild(peepholeStayRow.row);

    const peepholeLensSlotRow = createActionRow({
      label: '自定义窥探窗插件扩展',
      caption: '预留外部插件自定义窥探窗视效插槽（默认：实时深空直通）',
      valueText: '默认直通',
      showChevron: false,
      onClick: () => {}
    });
    peepholeCard.appendChild(peepholeLensSlotRow.row);
    wrap.appendChild(peepholeCard);

    // ── 分类 1.8：声音与语音播报（D5 Option A：全局静音 / 播报倍速 / 分插件声音开关） ──
    const audioCard = createCategoryCard(
      '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M11 5L6 9H3v6h3l5 4V5z"/><path d="M15.5 8.5a5 5 0 0 1 0 7"/><path d="M18.5 5.5a9 9 0 0 1 0 13"/></svg>',
      '声音与语音播报'
    );
    const initialAudioCfg = (latestKernel && latestKernel.audioSettings) || {
      globalMuted: false,
      speechSpeed: 1.0,
      mutedPluginIds: []
    };

    const globalMuteRow = createSwitchRow({
      label: '全局静音',
      caption: '一键静音所有插件的单词发音与系统提示音',
      initialOn: Boolean(initialAudioCfg.globalMuted),
      onToggle: (next) => {
        latestKernel.audioSettings = Object.assign({}, latestKernel.audioSettings || {}, { globalMuted: next });
        postToHost({ type: 'SET_AUDIO_PREFERENCES', globalMuted: next });
        refreshSettingsDom();
      }
    });
    audioCard.appendChild(globalMuteRow.row);

    const speedSteps = [0.75, 1.0, 1.25, 1.5];
    const formatSpeed = (spd) => `${Number(spd || 1.0).toFixed(Number(spd || 1.0) % 0.5 === 0 ? 1 : 2)}x`;
    const audioSpeedRow = createActionRow({
      label: '默认发音倍速',
      caption: '词卡与语音音频的默认播放倍速（点击循环切换）',
      valueText: formatSpeed(initialAudioCfg.speechSpeed),
      showChevron: true,
      onClick: () => {
        const curCfg = (latestKernel && latestKernel.audioSettings) || { speechSpeed: 1.0 };
        const curSpd = Number(curCfg.speechSpeed || 1.0);
        const idx = speedSteps.findIndex((v) => Math.abs(v - curSpd) < 0.08);
        const nextSpd = speedSteps[(idx + 1) % speedSteps.length];
        latestKernel.audioSettings = Object.assign({}, curCfg, { speechSpeed: nextSpd });
        postToHost({ type: 'SET_AUDIO_PREFERENCES', speechSpeed: nextSpd });
        refreshSettingsDom();
      }
    });
    audioCard.appendChild(audioSpeedRow.row);

    const perPluginSoundContainer = document.createElement('div');
    perPluginSoundContainer.className = 'mk-per-plugin-sound-list';
    audioCard.appendChild(perPluginSoundContainer);
    wrap.appendChild(audioCard);

    // ── 分类 2：数据备份（普通用户日常备份与换机还原） ─────────────────────
    const backupCard = createCategoryCard(
      '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M12 4v10m0 0l-3.5-3.5M12 14l3.5-3.5M5 18h14"/></svg>',
      '数据备份'
    );
    backupCard.appendChild(createActionRow({
      label: '备份与恢复',
      caption: '导出加密备份文件，或从备份文件还原应用数据',
      valueText: '管理',
      showChevron: true,
      onClick: () => postToHost({ type: 'OPEN_SECURITY_CENTER', section: 'BACKUP' })
    }).row);
    wrap.appendChild(backupCard);

    // ── 分类 3：隐私与高级设置（普通用户非常用项统一跳转至独立隐私页） ─────
    const privacyCard = createCategoryCard(
      '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"><path d="M12 3l7 3v6c0 4.6-3 7.9-7 9-4-1.1-7-4.4-7-9V6l7-3z"/></svg>',
      '隐私与高级'
    );
    const privacyRow = createActionRow({
      label: '隐私与高级设置',
      caption: '应用锁、权限管理、插件开关、设备信息与故障排查',
      valueText: '前往',
      showChevron: true,
      onClick: () => postToHost({ type: 'OPEN_SECURITY_CENTER', section: 'SECURITY' })
    });
    privacyCard.appendChild(privacyRow.row);
    wrap.appendChild(privacyCard);

    container.appendChild(wrap);

    settingsDomRefs = {
      tierVal: tierHeader.valNode,
      pillBtns,
      tierConfirmBtn,
      idleSleepRow,
      grainRow,
      peepholeSwitchRow,
      peepholeStayVal: peepholeStayRow.valNode,
      globalMuteRow,
      audioSpeedVal: audioSpeedRow.valNode,
      perPluginSoundContainer,
      perPluginRowsSig: '',
      cacheVal: cacheRow.valNode,
      privacyVal: privacyRow.valNode
    };
    refreshSettingsDom();
  }

  function refreshSettingsDom() {
    if (!settingsDomRefs) return;
    const refs = settingsDomRefs;
    const app = global.planetariumApp;

    const activeTier = normalizeTier(
      committedRenderTier ||
      (app && typeof app.getRenderTier === 'function' ? app.getRenderTier() : latestKernel.renderQualityMode)
    );
    const selectedTier = pendingRenderTier ? normalizeTier(pendingRenderTier) : activeTier;
    const hasPendingTier = selectedTier !== activeTier;
    const stats = app && typeof app.getGpuCacheStats === 'function'
      ? app.getGpuCacheStats()
      : { estimatedMb: 0 };

    refs.tierVal.textContent = TIER_LABELS[activeTier] || '标准';
    TIER_ORDER.forEach((id) => {
      if (refs.pillBtns[id]) {
        refs.pillBtns[id].classList.toggle('active', selectedTier === id);
      }
    });
    if (refs.tierConfirmBtn) {
      refs.tierConfirmBtn.disabled = !hasPendingTier;
      refs.tierConfirmBtn.classList.toggle('ready', hasPendingTier);
      refs.tierConfirmBtn.textContent = hasPendingTier
        ? `确认切换为「${TIER_LABELS[selectedTier]}」`
        : '确认切换';
    }

    if (app && typeof app.getIdleSleepEnabled === 'function') {
      refs.idleSleepRow.setVisual(app.getIdleSleepEnabled());
    }
    if (app && typeof app.getPaperGrainEnabled === 'function') {
      refs.grainRow.setVisual(app.getPaperGrainEnabled());
    }
    if (app && typeof app.getPeepholeConfig === 'function') {
      const peep = app.getPeepholeConfig();
      if (refs.peepholeSwitchRow) refs.peepholeSwitchRow.setVisual(peep.enabled !== false);
      if (refs.peepholeStayVal) {
        const ms = Number(peep.stayMs || 8500);
        refs.peepholeStayVal.textContent = `${(ms / 1000).toFixed(ms % 1000 === 0 ? 0 : 1)} 秒`;
      }
    }

    const audioCfg = (latestKernel && latestKernel.audioSettings) || {
      globalMuted: false,
      speechSpeed: 1.0,
      mutedPluginIds: []
    };
    if (refs.globalMuteRow) {
      refs.globalMuteRow.setVisual(Boolean(audioCfg.globalMuted));
    }
    if (refs.audioSpeedVal) {
      const spd = Number(audioCfg.speechSpeed || 1.0);
      refs.audioSpeedVal.textContent = `${spd.toFixed(spd % 0.5 === 0 ? 1 : 2)}x`;
    }

    const plugins = Array.isArray(latestKernel.plugins) ? latestKernel.plugins : [];
    if (refs.perPluginSoundContainer) {
      const mutedSet = new Set(Array.isArray(audioCfg.mutedPluginIds) ? audioCfg.mutedPluginIds : []);
      const soundEligiblePlugins = plugins.filter(
        (p) => p && p.id && p.id !== 'audio' && p.id !== 'connections' && Array.isArray(p.homeEntries) && p.homeEntries.length > 0
      );
      const nextSig = soundEligiblePlugins.map((p) => `${p.id}:${mutedSet.has(p.id) ? 0 : 1}`).join('|');
      if (nextSig !== refs.perPluginRowsSig) {
        refs.perPluginRowsSig = nextSig;
        refs.perPluginSoundContainer.innerHTML = '';
        soundEligiblePlugins.forEach((p) => {
          const enabled = !mutedSet.has(p.id);
          const pRow = createSwitchRow({
            label: `「${p.displayName || p.id}」声音`,
            caption: '允许该模块通过系统音频通道播放发音或提示音',
            initialOn: enabled,
            onToggle: (nextOn) => {
              const curMuted = new Set(
                (latestKernel.audioSettings && latestKernel.audioSettings.mutedPluginIds) || []
              );
              if (nextOn) curMuted.delete(p.id); else curMuted.add(p.id);
              latestKernel.audioSettings = Object.assign({}, latestKernel.audioSettings || {}, {
                mutedPluginIds: Array.from(curMuted)
              });
              postToHost({
                type: 'SET_AUDIO_PREFERENCES',
                pluginId: p.id,
                pluginSoundEnabled: nextOn
              });
              refs.perPluginRowsSig = '';
              refreshSettingsDom();
            }
          });
          refs.perPluginSoundContainer.appendChild(pRow.row);
        });
      }
    }

    refs.cacheVal.textContent = stats.estimatedMb > 0 ? `~${stats.estimatedMb} MB · 清理` : '清理';

    const quarantinedCount = plugins.filter((p) => p.state === 'QUARANTINED' || p.state === 'DATA_LOCKED').length;
    refs.privacyVal.textContent = quarantinedCount > 0 ? `${quarantinedCount} 项异常` : '前往';
  }

  /* =========================================================================
     通用副券插件独立折叠项与「主票 / 联票」分流器
     - 每个声明了 homeEntries 的业务插件在副券独立占据一个一级项；
     - 含多个子项时原位展开（复用原版 .stub-subitems-list）；
     - MAIN_TICKET 交互服务项回主票，SUB_TICKET 功能项展开联票或跳转原生页。
     ========================================================================= */
  // Report only the visible intersection. Coordinates are normalized to the WebView's
  // viewport; the native host validates them before placing its clipped Compose content.
  // Geometry is reported on layout/transform changes, not by a perpetual animation loop.
  // Both native ticket slots use the same viewport intersection and precision.
  // The main ticket alone supplies an inset for its existing glass border.
  function normalizedTicketBounds(slotRect, clipRect, width, height, inset) {
    const left = Math.max(0, slotRect.left + inset, clipRect.left);
    const top = Math.max(0, slotRect.top + inset, clipRect.top);
    const right = Math.min(width, slotRect.right - inset, clipRect.right);
    const bottom = Math.min(height, slotRect.bottom - inset, clipRect.bottom);
    if (!(width > 0 && height > 0 && right > left && bottom > top)) return null;
    const round = (value) => Math.round(value * 10000) / 10000;
    return {
      left: round(left / width), top: round(top / height),
      right: round(right / width), bottom: round(bottom / height)
    };
  }

  function isPluginUnavailable(state) {
    return state === 'DISABLED' || state === 'QUARANTINED' || state === 'DATA_LOCKED';
  }

  function installMainTicketSlotReporter(app) {
    const slot = document.getElementById('glassFoldViewport');
    const clip = document.getElementById('glassSheetClip');
    if (!slot || !clip || !app.glassController) return;
    let scheduled = false;
    let previous = '';
    function report() {
      scheduled = false;
      const width = global.innerWidth;
      const height = global.innerHeight;
      const bounds = normalizedTicketBounds(
        slot.getBoundingClientRect(), clip.getBoundingClientRect(), width, height, 12
      );
      const payload = bounds
        ? { type: 'MAIN_TICKET_BOUNDS', visible: true, ...bounds }
        : { type: 'MAIN_TICKET_BOUNDS', visible: false };
      const signature = JSON.stringify(payload);
      if (signature !== previous && postToHost(payload)) previous = signature;
    }
    function schedule() {
      if (scheduled) return;
      scheduled = true;
      global.requestAnimationFrame(report);
    }
    const controller = app.glassController;
    const originalCommit = controller.commitVisualTransform.bind(controller);
    controller.commitVisualTransform = function () {
      originalCommit();
      schedule();
    };
    if (typeof global.ResizeObserver === 'function') {
      const observer = new global.ResizeObserver(schedule);
      observer.observe(slot);
      observer.observe(clip);
    }
    global.addEventListener('resize', schedule);
    document.addEventListener('visibilitychange', schedule);
    schedule();
  }

  function dispatchPluginEntryNavigation(plugin, entry) {
    const app = global.planetariumApp;
    if (!app) return;
    if (app.stubController) app.stubController.setOpen(false);
    syncOverlayState();

    if (isPluginUnavailable(plugin.state)) {
      postToHost({ type: 'OPEN_SECURITY_CENTER', section: 'RELIABILITY' });
      return;
    }

    if (entry.target === 'MAIN_TICKET') {
      if (app.subTicket && app.subTicket.isOpen) app.subTicket.close('left');
      if (entry.chartId && app.starfield) {
        app.starfield.setActiveChart(entry.chartId, {});
        if (app.glassController) app.glassController.renderFrostedBackdrop(app.starfield);
        app.wakeRenderLoop(1200);
      }
    }

    postToHost({
      type: 'OPEN_PLUGIN_ROUTE',
      pluginId: plugin.id,
      path: entry.routePath || 'main'
    });
  }

  function syncPluginsIntoShellSlots() {
    const app = global.planetariumApp;
    if (!app) return;
    const plugins = Array.isArray(latestKernel.plugins) ? latestKernel.plugins : [];
    const signature = JSON.stringify(
      plugins.map((p) => [p.id, p.state, p.displayName, p.diagnosticReason, p.homeEntries])
    );
    if (signature === lastMountedSignature) return;
    lastMountedSignature = signature;

    const navSlot = document.getElementById('stubPluginNavSlot');
    if (!navSlot) return;
    navSlot.innerHTML = '';

    plugins.forEach((p) => {
      const entries = Array.isArray(p.homeEntries) ? p.homeEntries : [];
      if (entries.length === 0) return;

      const isUnavailable = isPluginUnavailable(p.state);
      const secTag = isUnavailable
        ? p.state.slice(0, 4)
        : (entries[0].secCode || p.id.slice(0, 4).toUpperCase());

      if (entries.length === 1) {
        const single = entries[0];
        app.registerStubChapter({
          id: `plugin-${p.id}`,
          title: p.displayName || single.title,
          secLabel: secTag,
          code: `PLUGIN // ${p.id.toUpperCase()}`,
          onSelect: () => dispatchPluginEntryNavigation(p, single)
        });
      } else {
        app.registerStubChapter({
          id: `plugin-${p.id}`,
          title: p.displayName,
          secLabel: secTag,
          code: `PLUGIN // ${p.id.toUpperCase()}`,
          subItems: entries.map((entry) => ({
            name: entry.title,
            subtitle: isUnavailable
              ? '模块已停用或异常，点击前往高级设置处理'
              : (entry.subtitle || ''),
            icon: entry.iconSymbol || '#icon-starburst',
            coord: entry.badgeCode || (entry.target === 'SUB_TICKET' ? '联票' : '主票'),
            onSelect: () => dispatchPluginEntryNavigation(p, entry)
          }))
        });
      }
    });
  }

  function applyMainTicketChart() {
    if (!selectedMainTicket) return;
    const key = `${selectedMainTicket.pluginId}\u0000${selectedMainTicket.path}`;
    if (key === appliedMainTicketKey) return;
    const plugins = Array.isArray(latestKernel.plugins) ? latestKernel.plugins : [];
    const plugin = plugins.find((p) => p.id === selectedMainTicket.pluginId && !isPluginUnavailable(p.state));
    const entry = plugin && Array.isArray(plugin.homeEntries) && plugin.homeEntries.find((e) =>
      e.target === 'MAIN_TICKET' && (e.routePath || 'main') === selectedMainTicket.path);
    if (!entry) return; // A fresh snapshot may arrive after the selection message.
    const app = global.planetariumApp;
    if (entry.chartId && app && app.starfield) {
      app.starfield.setActiveChart(entry.chartId, {});
      if (app.glassController) app.glassController.renderFrostedBackdrop(app.starfield);
      app.wakeRenderLoop(1200);
    }
    appliedMainTicketKey = key;
  }

  // The plugin route is authoritative in the native router. The Web template only
  // provides a clipped body slot; never open it before a sensitive route is unlocked.
  function reportSubBounds(visible) {
    const app = global.planetariumApp;
    const route = renderedSubTicket;
    if (!route || !app || !app.subTicket) return;
    const base = { type: 'SUB_TICKET_BOUNDS', pluginId: route.pluginId, path: route.path, session: route.session, visible: false };
    const body = app.subTicket.slots && app.subTicket.slots.body;
    const root = app.subTicket.rootEl;
    if (visible && app.subTicket.isOpen && body && root && global.innerWidth > 0 && global.innerHeight > 0) {
      const bounds = normalizedTicketBounds(
        body.getBoundingClientRect(), root.getBoundingClientRect(), global.innerWidth, global.innerHeight, 0
      );
      if (bounds) {
        Object.assign(base, { visible: true, ...bounds });
        if (body.firstElementChild) body.firstElementChild.textContent = '';
      }
    }
    postToHost(base);
  }

  function scheduleSubBounds() {
    if (subMeasureTimer) clearTimeout(subMeasureTimer);
    reportSubBounds(false);
    // The template animates for 420 ms. Do not place an untransformed native
    // rectangle over a moving/rotated Web ticket or an active swipe.
    subMeasureTimer = setTimeout(() => { subMeasureTimer = null; reportSubBounds(true); }, 480);
  }

  function applySubTicketSelection() {
    const app = global.planetariumApp;
    if (!app || !app.subTicket) return;
    const same = (a, b) => a && b && a.pluginId === b.pluginId && a.path === b.path && a.session === b.session;
    if (!selectedSubTicket) {
      if (renderedSubTicket) {
        reportSubBounds(false);
        renderedSubTicket = null;
        if (app.subTicket.isOpen && app.subTicket.activePageId === 'host-plugin') {
          suppressSubClose = true;
          app.subTicket.close('left');
          suppressSubClose = false;
        }
      }
      return;
    }
    const plugins = Array.isArray(latestKernel.plugins) ? latestKernel.plugins : [];
    const plugin = plugins.find((p) => p.id === selectedSubTicket.pluginId && ['REGISTERED','INACTIVE','ACTIVE'].includes(p.state));
    const entry = plugin && Array.isArray(plugin.homeEntries) && plugin.homeEntries.find((e) => e.target === 'SUB_TICKET' && (e.routePath || 'main') === (selectedSubTicket.entryPath || selectedSubTicket.path));
    if (!entry) return; // Selection can precede its trusted snapshot.
    if (same(renderedSubTicket, selectedSubTicket) && app.subTicket.isOpen && app.subTicket.activePageId === 'host-plugin') return;
    if (renderedSubTicket) reportSubBounds(false);
    renderedSubTicket = { pluginId: selectedSubTicket.pluginId, path: selectedSubTicket.path, session: selectedSubTicket.session };
    if (app.stubController && app.stubController.isOpen) app.stubController.setOpen(false);
    app.subTicket.open({ id: 'host-plugin', title: entry.title || plugin.displayName, subtitle: entry.subtitle || '模块功能', code: entry.secCode || 'PLUGIN // MODULE', serial: 'LOCAL\nMODULE', renderBody: (body) => { const notice = document.createElement('div'); notice.textContent = '正在打开模块…'; body.replaceChildren(notice); } });
    scheduleSubBounds();
  }

  function handleHostEnvelope(msg) {
    if (!msg || typeof msg !== 'object') return;
    if (msg.type === 'SUB_TICKET_SELECTION') {
      const payload = msg.payload || {};
      selectedSubTicket = payload.pluginId && payload.path && payload.session ? payload : null;
      applySubTicketSelection();
      return;
    }
    if (msg.type === 'MAIN_TICKET_SELECTION') {
      const payload = msg.payload || {};
      selectedMainTicket = payload.pluginId && payload.path ? payload : null;
      if (!selectedMainTicket) appliedMainTicketKey = '';
      applyMainTicketChart();
      return;
    }
    if (msg.type === 'KERNEL_SNAPSHOT' && msg.payload) {
      latestKernel = msg.payload;
      if (latestKernel.renderQualityMode) {
        applyRenderQualityChoice(latestKernel.renderQualityMode, false);
      }
      syncPluginsIntoShellSlots();
      applyMainTicketChart();
      applySubTicketSelection();
      refreshSettingsDom();
    }
  }

  function receiveHostMessage(rawJson) {
    try {
      const msg = typeof rawJson === 'string' ? JSON.parse(rawJson) : rawJson;
      handleHostEnvelope(msg);
    } catch (_err) {
      // 忽略格式异常的桥接消息
    }
  }

  global.__onPlanetariumHostEnvelope = function (envelopeObj) {
    handleHostEnvelope(envelopeObj);
  };

  global.__onPlanetariumHostProbe = function (_reportObj) {
    // 兼容旧版回调占位，设备信息已收口至原生隐私与高级设置页
  };

  global.__handlePlanetariumHostBack = function () {
    const app = global.planetariumApp;
    if (!app) return false;
    if (app.subTicket && app.subTicket.isOpen) {
      app.subTicket.close('left');
      syncOverlayState();
      return true;
    }
    if (app.stubController && app.stubController.isOpen) {
      app.stubController.setOpen(false);
      syncOverlayState();
      return true;
    }
    return false;
  };

  function syncOverlayState() {
    const app = global.planetariumApp;
    if (!app) return;
    const isSubOpen = Boolean(app.subTicket && app.subTicket.isOpen);
    const isStubOpen = Boolean(app.stubController && app.stubController.isOpen);
    postToHost({
      type: 'NAV_OVERLAY_STATE',
      hasOpenOverlay: isSubOpen || isStubOpen
    });
  }

  function wireHostShell() {
    injectHostStyles();
    const app = global.planetariumApp;
    if (!app || !app.subTicket) return;
    if (typeof app.getRenderTier === 'function') {
      committedRenderTier = normalizeTier(app.getRenderTier());
    }

    // 1. 注册副券「用户账户」离线说明页
    app.subTicket.registerPage('account', {
      title: '用户账户',
      code: 'LOCAL // OFFLINE',
      subtitle: '离线运行与本地存储说明',
      serial: 'LOCAL\nOFFLINE',
      renderBody: (bodySlot) => {
        buildAccountEasterEggDom(bodySlot);
      }
    });

    // 2. 注册联票「系统设置」页（常用设置）
    app.subTicket.registerPage('settings', {
      title: '系统设置',
      code: 'SETTINGS',
      subtitle: '常用显示、缓存与备份设置',
      serial: 'SETTINGS\nGENERAL',
      renderBody: (bodySlot) => {
        buildSettingsDomOnce(bodySlot);
        postToHost({ type: 'REQUEST_KERNEL_SNAPSHOT' });
      },
      onShow: () => {
        pendingRenderTier = null;
        refreshSettingsDom();
        postToHost({ type: 'REQUEST_KERNEL_SNAPSHOT' });
      }
    });

    const prevOnStateChange = app.subTicket.onStateChange;
    app.subTicket.onStateChange = function (isOpen, pageId) {
      if (typeof prevOnStateChange === 'function') {
        prevOnStateChange(isOpen, pageId);
      }
      if (renderedSubTicket && (!isOpen || pageId !== 'host-plugin') && !suppressSubClose) {
        const closed = renderedSubTicket;
        reportSubBounds(false);
        renderedSubTicket = null;
        selectedSubTicket = null; // Do not reopen from a later snapshot while the host pops the route.
        postToHost({ type: 'SUB_TICKET_CLOSED', pluginId: closed.pluginId, path: closed.path, session: closed.session });
      }
      syncOverlayState();
    };
    const subRoot = app.subTicket.rootEl;
    if (subRoot && typeof subRoot.addEventListener === 'function') {
      subRoot.addEventListener('pointerdown', () => { if (renderedSubTicket) reportSubBounds(false); });
      subRoot.addEventListener('pointerup', () => { if (renderedSubTicket) scheduleSubBounds(); });
      subRoot.addEventListener('pointercancel', () => { if (renderedSubTicket) scheduleSubBounds(); });
      subRoot.addEventListener('transitionend', () => { if (renderedSubTicket) scheduleSubBounds(); });
      if (typeof global.ResizeObserver === 'function' && app.subTicket.slots && app.subTicket.slots.body) {
        const subObserver = new global.ResizeObserver(() => { if (renderedSubTicket) scheduleSubBounds(); });
        subObserver.observe(app.subTicket.slots.body);
      }
      global.addEventListener('resize', () => { if (renderedSubTicket) scheduleSubBounds(); });
    }

    if (app.stubController && typeof app.stubController.setOpen === 'function') {
      const origSetOpen = app.stubController.setOpen.bind(app.stubController);
      app.stubController.setOpen = function (open) {
        origSetOpen(open);
        syncOverlayState();
      };
    }

    if (global.planetariumHost && typeof global.planetariumHost.addEventListener === 'function') {
      global.planetariumHost.addEventListener('message', (event) => {
        receiveHostMessage(event.data);
      });
    }

    installMainTicketSlotReporter(app);
    syncPluginsIntoShellSlots();
    postToHost({ type: 'REQUEST_KERNEL_SNAPSHOT' });
    syncOverlayState();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', () => setTimeout(wireHostShell, 0));
  } else {
    setTimeout(wireHostShell, 0);
  }
})(window);
