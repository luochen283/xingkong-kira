/**
 * Planetarium Sub-Ticket Template (独立通用副票展开联票模板包)
 *
 * 设计定位：
 * 1. 通用侧边栏展开/跳转页模板（非某单一业务页专属；当前主工程以「系统设置」作为测试实例挂载）。
 * 2. 视觉画风与左侧副票 (Stub) 完全统一：石墨夜蓝暗卡纸 + 盲压不透光齿孔折痕 + 冰青菱形锚点 + 原创 "Astral Ticket" 字体。
 * 3. 纯横向手势交互（无右上角退出按钮）：
 *    - 向左滑动：整页随手势左滑退出，回到主星空页；
 *    - 向右滑动：实时拉出并切换至左侧副票目录页，便于直接切换其他章节。
 */
(function (global) {
  'use strict';

  class SubTicketTemplate {
    constructor(options = {}) {
      this.hostEl = null;
      this.rootEl = null;
      this.svgEl = null;
      this.upperStubEl = null;
      this.slots = {};

      this.registry = new Map();
      // 移动端页面级 DOM 实例缓存池：已渲染的联票子页直接常驻复用，二次打开 0ms 免重建
      this.pageDomCache = new Map();
      this.activePageId = null;
      this.isOpen = false;

      this.cachedW = 0;
      this.cachedH = 0;
      this.cachedSeamY = 0;

      // 外部联动回调（与主星图/副票抽屉解耦通信）
      this.onStateChange = options.onStateChange || null;
      this.onSwipeRightProgress = options.onSwipeRightProgress || null;
      this.onSwipeRightCancel = options.onSwipeRightCancel || null;
      this.onSwitchToStub = options.onSwitchToStub || null;

      this.gesture = null;
      this.closeTimer = null;
    }

    /**
     * 注册一个需要通过副票二次展开/跳转的模块配置
     * @param {string} id - 模块唯一标识
     * @param {Object} config - { title, code, subtitle, serial, stubTag, voucherTag, renderBody, renderCornerExtra }
     */
    registerPage(id, config = {}) {
      // 重新注册时主动失效旧的页面 DOM 缓存
      this.pageDomCache.delete(id);
      this.registry.set(id, {
        id,
        title: config.title || '扩展模块',
        code: config.code || 'SEC-XX // MODULE',
        subtitle: config.subtitle || 'EXPANDED SUB-TICKET TEMPLATE',
        serial: config.serial || 'SHEET NO. NP-2025-EXT',
        stubTag: config.stubTag || 'SUB-VOUCHER · 联票副券',
        voucherTag: config.voucherTag || 'MAIN VOUCHER · 联票主券',
        cacheDom: config.cacheDom !== false,
        onShow: typeof config.onShow === 'function' ? config.onShow : null,
        renderBody: typeof config.renderBody === 'function' ? config.renderBody : null,
        renderCornerExtra: typeof config.renderCornerExtra === 'function' ? config.renderCornerExtra : null
      });
      return this;
    }

    /**
     * 将通用联票模板挂载到宿主容器（例如 #ticketShell）
     */
    mount(hostEl) {
      if (!hostEl) return this;
      this.hostEl = hostEl;

      const root = document.createElement('section');
      root.className = 'subticket-template-root';
      root.setAttribute('aria-label', '副票展开通用联票页');
      root.setAttribute('aria-hidden', 'true');

      root.innerHTML = `
        <svg class="subticket-geometry-svg" aria-hidden="true"></svg>

        <!-- 上半部：联票副券 (与左侧副票画风严格统一) -->
        <header class="subticket-upper-stub">
          <div class="st-upper-top-row">
            <div class="st-brand-group">
              <div class="st-brand-title">NATIONAL<br />PLANETARIUM</div>
              <div class="st-crosshair-deco" aria-hidden="true"></div>
              <p class="st-micro-label">A BRIGHTER<br />HUMANITY</p>
            </div>

            <div class="st-upper-right-meta">
              <div class="st-compass-mark" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.4" stroke-linecap="round">
                  <circle cx="12" cy="12" r="7.5"></circle>
                  <path d="M12 2.5v4M12 17.5v4M2.5 12h4M17.5 12h4"></path>
                  <circle cx="12" cy="12" r="1.8"></circle>
                </svg>
              </div>
              <div class="st-serial-code" data-st-slot="serial">SHEET NO.<br />NP-2025-EXT</div>
              <div class="st-corner-reserve-slot" data-st-slot="corner-extra"></div>
            </div>
          </div>

          <div class="st-upper-bottom-row">
            <div class="st-module-heading">
              <span class="st-chapter-diamond" aria-hidden="true"></span>
              <div class="st-module-titles">
                <span class="st-module-code" data-st-slot="code">SEC-XX // MODULE</span>
                <strong class="st-module-cn-title" data-st-slot="title">通用扩展页</strong>
              </div>
            </div>
            <div class="st-stub-badge" data-st-slot="stub-tag">SUB-VOUCHER · 联票副券</div>
          </div>
        </header>

        <!-- 中部不透光盲压齿孔折痕带 -->
        <div class="subticket-seam-band" aria-hidden="true"></div>

        <!-- 下半部：联票主券 (通用内容承载区，默认纯净暗卡纸留白) -->
        <div class="subticket-lower-main">
          <div class="st-main-top-bar">
            <span class="st-main-subtitle" data-st-slot="subtitle">EXPANDED SUB-TICKET TEMPLATE</span>
            <span class="st-main-voucher-tag" data-st-slot="voucher-tag">MAIN VOUCHER · 联票主券</span>
          </div>

          <div class="st-main-body-slot" data-st-slot="body"></div>

          <footer class="st-main-footer">
            <div class="st-footer-left">
              STARS CONNECT<br />US ALL
            </div>
            <div class="st-swipe-guide" aria-hidden="true">
              ◁ SWIPE EXIT  ·  ▷ STUB
            </div>
            <div class="st-footer-right">
              STARS CHART<br />ASTRAL CATALOGUE
            </div>
          </footer>
        </div>
      `;

      hostEl.appendChild(root);
      this.rootEl = root;
      this.svgEl = root.querySelector('.subticket-geometry-svg');
      this.upperStubEl = root.querySelector('.subticket-upper-stub');
      this.slots = {
        serial: root.querySelector('[data-st-slot="serial"]'),
        cornerExtra: root.querySelector('[data-st-slot="corner-extra"]'),
        code: root.querySelector('[data-st-slot="code"]'),
        title: root.querySelector('[data-st-slot="title"]'),
        stubTag: root.querySelector('[data-st-slot="stub-tag"]'),
        subtitle: root.querySelector('[data-st-slot="subtitle"]'),
        voucherTag: root.querySelector('[data-st-slot="voucher-tag"]'),
        body: root.querySelector('[data-st-slot="body"]')
      };

      this.bindSwipeEvents();
      this.updateGeometry(true);

      if (typeof ResizeObserver !== 'undefined') {
        this.resizeObserver = new ResizeObserver(() => this.updateGeometry(false));
        this.resizeObserver.observe(hostEl);
      }

      return this;
    }

    /**
     * 打开指定已注册模块 ID 或动态传入的侧边栏配置
     */
    open(idOrConfig = {}) {
      if (!this.rootEl) return;
      if (this.closeTimer) {
        clearTimeout(this.closeTimer);
        this.closeTimer = null;
      }

      let cfg;
      if (typeof idOrConfig === 'string') {
        cfg = this.registry.get(idOrConfig) || { id: idOrConfig, title: idOrConfig };
      } else {
        const base = idOrConfig.id ? (this.registry.get(idOrConfig.id) || {}) : {};
        cfg = { ...base, ...idOrConfig };
      }

      this.activePageId = cfg.id || 'custom';

      if (this.slots.title) this.slots.title.textContent = cfg.title || '扩展模块';
      if (this.slots.code) this.slots.code.textContent = cfg.code || 'SEC-XX // MODULE';
      if (this.slots.subtitle) this.slots.subtitle.textContent = cfg.subtitle || 'EXPANDED SUB-TICKET TEMPLATE';
      if (this.slots.stubTag) this.slots.stubTag.textContent = cfg.stubTag || 'SUB-VOUCHER · 联票副券';
      if (this.slots.voucherTag) this.slots.voucherTag.textContent = cfg.voucherTag || 'MAIN VOUCHER · 联票主券';
      if (this.slots.serial) {
        const rawSerial = cfg.serial || 'SHEET NO.\nNP-2025-EXT';
        this.slots.serial.innerHTML = rawSerial.replace(/\n/g, '<br />');
      }

      if (this.slots.cornerExtra) {
        this.slots.cornerExtra.innerHTML = '';
        if (typeof cfg.renderCornerExtra === 'function') {
          cfg.renderCornerExtra(this.slots.cornerExtra);
        }
      }

      if (this.slots.body) {
        const pageKey = this.activePageId;
        const canCache = Boolean(cfg.cacheDom && pageKey && typeof cfg.renderBody === 'function');

        if (canCache && this.pageDomCache.has(pageKey)) {
          const cachedView = this.pageDomCache.get(pageKey);
          if (this.slots.body.firstElementChild !== cachedView) {
            this.slots.body.replaceChildren(cachedView);
          }
          if (typeof cfg.onShow === 'function') {
            cfg.onShow(cachedView);
          }
        } else if (typeof cfg.renderBody === 'function') {
          if (canCache) {
            const pageWrap = document.createElement('div');
            pageWrap.className = 'st-cached-page-view';
            pageWrap.style.display = 'contents';
            cfg.renderBody(pageWrap);
            this.pageDomCache.set(pageKey, pageWrap);
            this.slots.body.replaceChildren(pageWrap);
            if (typeof cfg.onShow === 'function') {
              cfg.onShow(pageWrap);
            }
          } else {
            this.slots.body.replaceChildren();
            cfg.renderBody(this.slots.body);
          }
        } else {
          this.slots.body.replaceChildren();
        }
      }

      this.isOpen = true;
      this.rootEl.classList.remove('dragging');
      this.rootEl.style.transform = '';
      this.rootEl.style.opacity = '';
      this.rootEl.classList.add('open');
      this.rootEl.setAttribute('aria-hidden', 'false');

      this.updateGeometry(false);
      if (this.onStateChange) this.onStateChange(true, this.activePageId);
    }

    /**
     * 关闭模板页
     * @param {'left' | 'right'} exitDir - 'left': 左滑退出至主星图；'right': 右滑让位给副票抽屉
     */
    close(exitDir = 'left') {
      if (!this.rootEl || !this.isOpen) return;
      this.isOpen = false;
      this.rootEl.classList.remove('dragging');
      this.rootEl.setAttribute('aria-hidden', 'true');

      if (exitDir === 'left') {
        this.rootEl.style.transform = 'translate3d(-106%, 0, 0)';
        this.rootEl.style.opacity = '0';
      } else {
        this.rootEl.style.transform = 'translate3d(105%, 0, 0)';
        this.rootEl.style.opacity = '0';
      }
      this.rootEl.classList.remove('open');

      if (this.closeTimer) clearTimeout(this.closeTimer);
      this.closeTimer = setTimeout(() => {
        if (!this.isOpen && this.rootEl) {
          this.rootEl.style.transform = '';
          this.rootEl.style.opacity = '';
        }
      }, 440);

      if (this.onStateChange) this.onStateChange(false, this.activePageId);
    }

    /**
     * 绘制与副票画风一致的外框、四角微缩刻线与「实心不透光盲压齿孔折痕线」
     * 绝不使用透明 mask 穿透底层星图，彻底杜绝齿孔漏光！
     */
    updateGeometry(force = false) {
      if (!this.rootEl || !this.svgEl || !this.hostEl) return;
      const rect = this.hostEl.getBoundingClientRect();
      const W = Math.round(rect.width);
      const H = Math.round(rect.height);
      if (W <= 0 || H <= 0) return;

      const subH = (this.upperStubEl && this.upperStubEl.offsetHeight) || Math.round(H * 0.265);
      const seamY = Math.round(subH + 7);

      if (!force && W === this.cachedW && H === this.cachedH && seamY === this.cachedSeamY) {
        return;
      }
      this.cachedW = W;
      this.cachedH = H;
      this.cachedSeamY = seamY;

      const R = 20;
      const notchRx = 9.5;
      const notchRy = 9.5;
      const marginX = 26;
      const availW = Math.max(120, W - marginX * 2);
      const holeCount = Math.max(12, Math.round(availW / 22) + 1);
      const stepX = availW / (holeCount - 1);
      const holeRx = 4.6;
      const holeRy = 2.4;

      let blindHolesMarkup = '';
      for (let i = 0; i < holeCount; i++) {
        const cx = (marginX + i * stepX).toFixed(2);
        blindHolesMarkup += `
          <!-- 实心深渊底衬盲孔：完全不透光，与副票右侧齿孔同款冷灰蓝压边 -->
          <ellipse cx="${cx}" cy="${seamY}" rx="${holeRx}" ry="${holeRy}"
                   fill="hsl(228, 46%, 1.8%)" />
          <ellipse cx="${cx}" cy="${(seamY - 0.45).toFixed(2)}" rx="${holeRx + 0.4}" ry="${holeRy + 0.4}"
                   fill="none" stroke="hsla(232, 85%, 1.5%, 0.94)" stroke-width="1.0" />
          <ellipse cx="${cx}" cy="${seamY}" rx="${holeRx + 0.15}" ry="${holeRy + 0.15}"
                   fill="none" stroke="hsla(212, 48%, 68%, 0.34)" stroke-width="0.9" />
        `;
      }

      const cornerTicks = (x0, y0, x1, y1, arm = 8) => `
        <path d="M ${x0} ${y0 + arm} V ${y0} H ${x0 + arm}
                 M ${x1 - arm} ${y0} H ${x1} V ${y0 + arm}
                 M ${x0} ${y1 - arm} V ${y1} H ${x0 + arm}
                 M ${x1 - arm} ${y1} H ${x1} V ${y1 - arm}"
              fill="none" stroke="hsla(212, 42%, 66%, 0.24)" stroke-width="0.9" />
      `;

      this.svgEl.setAttribute('viewBox', `0 0 ${W} ${H}`);
      this.svgEl.innerHTML = `
        <defs>
          <linearGradient id="stOuterRimGrad" x1="0%" y1="0%" x2="100%" y2="100%">
            <stop offset="0%" stop-color="hsla(196, 75%, 78%, 0.46)" />
            <stop offset="40%" stop-color="hsla(218, 38%, 36%, 0.28)" />
            <stop offset="75%" stop-color="hsla(222, 38%, 32%, 0.26)" />
            <stop offset="100%" stop-color="hsla(198, 72%, 74%, 0.42)" />
          </linearGradient>
          <linearGradient id="stSeamCreaseGrad" x1="0%" y1="0%" x2="100%" y2="0%">
            <stop offset="0%" stop-color="hsla(210, 52%, 70%, 0.36)" />
            <stop offset="50%" stop-color="hsla(216, 38%, 52%, 0.18)" />
            <stop offset="100%" stop-color="hsla(210, 52%, 70%, 0.36)" />
          </linearGradient>
        </defs>

        <!-- 整票圆角外框（与主票和副票一致） -->
        <rect x="0.75" y="0.75" width="${W - 1.5}" height="${H - 1.5}" rx="${R}"
              fill="none" stroke="url(#stOuterRimGrad)" stroke-width="1.4" />

        <!-- 横向压痕虚线（副票同款冷蓝虚线折痕） -->
        <line x1="${notchRx + 6}" y1="${seamY}" x2="${W - notchRx - 6}" y2="${seamY}"
              stroke="url(#stSeamCreaseGrad)" stroke-width="1.2" stroke-dasharray="3 4" />

        <!-- 左右边缘实心不透光半圆咬口 -->
        <ellipse cx="0" cy="${seamY}" rx="${notchRx}" ry="${notchRy}"
                 fill="hsl(230, 48%, 2.0%)" stroke="hsla(210, 48%, 68%, 0.42)" stroke-width="1.1" />
        <ellipse cx="${W}" cy="${seamY}" rx="${notchRx}" ry="${notchRy}"
                 fill="hsl(230, 48%, 2.0%)" stroke="hsla(210, 48%, 68%, 0.42)" stroke-width="1.1" />

        ${blindHolesMarkup}

        <!-- 副券与主券边缘角落极简套准刻线 -->
        ${cornerTicks(12, 12, W - 12, seamY - 11, 7)}
        ${cornerTicks(12, seamY + 11, W - 12, H - 12, 8)}
      `;
    }

    /**
     * 纯横向滑动交互：
     * - 向左滑动 (dx < 0)：实时跟手左推页面，松手达阈值后左滑退出回主星图
     * - 向右滑动 (dx > 0)：实时跟手拉出左侧副票目录，松手达阈值后无缝切换至副票目录
     */
    bindSwipeEvents() {
      this.rootEl.addEventListener('pointerdown', (e) => {
        if (!this.isOpen) return;
        if (e.target.closest('button, a, input, select, textarea, [data-interactive="true"]')) {
          return;
        }
        this.gesture = {
          pointerId: e.pointerId,
          startX: e.clientX,
          startY: e.clientY,
          lastX: e.clientX,
          velocityX: 0,
          lockedAxis: null // 'x' | 'y'
        };
      });

      this.rootEl.addEventListener('pointermove', (e) => {
        if (!this.isOpen || !this.gesture || this.gesture.pointerId !== e.pointerId) return;
        const dx = e.clientX - this.gesture.startX;
        const dy = e.clientY - this.gesture.startY;

        if (!this.gesture.lockedAxis) {
          if (Math.abs(dx) > 9 && Math.abs(dx) >= Math.abs(dy) * 1.1) {
            this.gesture.lockedAxis = 'x';
            this.rootEl.classList.add('dragging');
            this.rootEl.setPointerCapture(e.pointerId);
          } else if (Math.abs(dy) > 12) {
            this.gesture.lockedAxis = 'y';
            return;
          } else {
            return;
          }
        }

        if (this.gesture.lockedAxis !== 'x') return;

        this.gesture.velocityX = e.clientX - this.gesture.lastX;
        this.gesture.lastX = e.clientX;
        const sheetW = this.cachedW || 380;

        if (dx <= 0) {
          // 向左滑动：跟手退出至主星图
          if (this.onSwipeRightCancel) this.onSwipeRightCancel();
          const rot = Math.max(-2.2, dx * 0.0045);
          const alpha = Math.max(0.45, 1 + (dx / sheetW) * 0.35);
          this.rootEl.style.transform = `translate3d(${dx.toFixed(1)}px, 0, 0) rotate(${rot.toFixed(2)}deg)`;
          this.rootEl.style.opacity = alpha.toFixed(3);
        } else {
          // 向右滑动：实时联动拉出左侧副票抽屉，同时当前联票微幅右移退让
          const stubProgress = Math.min(1.04, dx / Math.max(220, sheetW * 0.64));
          if (this.onSwipeRightProgress) {
            this.onSwipeRightProgress(stubProgress);
          }
          const shiftRight = dx * 0.28;
          this.rootEl.style.transform = `translate3d(${shiftRight.toFixed(1)}px, 0, 0)`;
          this.rootEl.style.opacity = Math.max(0.55, 1 - stubProgress * 0.35).toFixed(3);
        }
      });

      const finishGesture = (e) => {
        if (!this.gesture || (e && this.gesture.pointerId !== e.pointerId)) return;
        const g = this.gesture;
        this.gesture = null;

        if (e && this.rootEl.hasPointerCapture(e.pointerId)) {
          this.rootEl.releasePointerCapture(e.pointerId);
        }

        if (g.lockedAxis !== 'x') return;

        const dx = (e ? e.clientX : g.lastX) - g.startX;
        const sheetW = this.cachedW || 380;

        if (dx < -sheetW * 0.20 || g.velocityX < -3.8) {
          // 左滑达阈值：退出第三页，回到主星空页
          if (this.onSwipeRightCancel) this.onSwipeRightCancel();
          this.close('left');
        } else if (dx > 56 || g.velocityX > 3.8) {
          // 右滑达阈值：切换回左侧副票目录页
          if (this.onSwitchToStub) {
            this.onSwitchToStub();
          }
          this.close('right');
        } else {
          // 未达阈值：平滑回弹保持当前联票页
          if (this.onSwipeRightCancel) this.onSwipeRightCancel();
          this.rootEl.classList.remove('dragging');
          this.rootEl.style.transform = '';
          this.rootEl.style.opacity = '';
        }
      };

      this.rootEl.addEventListener('pointerup', finishGesture);
      this.rootEl.addEventListener('pointercancel', finishGesture);
    }
  }

  global.SubTicketTemplate = SubTicketTemplate;
})(window);
