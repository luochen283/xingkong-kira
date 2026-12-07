'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync('app/src/main/shell-assets/planetarium/bridge/host-bridge.js', 'utf8');
const messages = [], frames = [], listeners = {}, registrations = [];
let slotRect = {left: 20, top: 200, right: 380, bottom: 700};
let clipRect = {left: 16, top: 0, right: 384, bottom: 650};
const nodes = {
  glassFoldViewport: {getBoundingClientRect: () => slotRect},
  glassSheetClip: {getBoundingClientRect: () => clipRect},
  stubPluginNavSlot: {innerHTML: ''}
};
const document = {
  readyState: 'loading', head: {appendChild() {}},
  getElementById: (id) => nodes[id] || null,
  createElement: () => ({}),
  addEventListener: (name, fn) => { listeners['doc:' + name] = fn; }
};
let commits = 0, subClosed = 0;
const charts = [];
const app = {
  starfield: {setActiveChart(id) { charts.push(id); }},
  glassController: { commitVisualTransform() { commits++; }, renderFrostedBackdrop() {} },
  stubController: {isOpen: false, setOpen(open) { this.isOpen = open; }},
  subTicket: {isOpen: false, registerPage() {}, close() { this.isOpen = false; subClosed++; }},
  registerStubChapter(config) { registrations.push(config); },
  getRenderTier() { return 'ultra'; },
  wakeRenderLoop() {}
};
const window = {
  innerWidth: 400, innerHeight: 800, planetariumApp: app,
  planetariumHost: {postMessage(text) { messages.push(JSON.parse(text)); }, addEventListener() {}},
  requestAnimationFrame(fn) { frames.push(fn); },
  addEventListener(name, fn) { listeners['win:' + name] = fn; },
  ResizeObserver: class { constructor(fn) { this.fn = fn; } observe() {} }
};
const context = {window, document, setTimeout: (fn) => fn(), clearTimeout() {}, console};
vm.runInNewContext(source, context);
listeners['doc:DOMContentLoaded']();
const flush = () => { while (frames.length) frames.shift()(); };
flush();
let bounds = messages.filter(x => x.type === 'MAIN_TICKET_BOUNDS');
assert.deepEqual(bounds.at(-1), {type:'MAIN_TICKET_BOUNDS',visible:true,left:.08,top:.265,right:.92,bottom:.8125});
app.glassController.commitVisualTransform(); app.glassController.commitVisualTransform(); flush();
assert.equal(commits, 2);
assert.equal(messages.filter(x => x.type === 'MAIN_TICKET_BOUNDS').length, 1, 'unchanged geometry is deduplicated');
slotRect = {left: 20, top: 300, right: 380, bottom: 750};
app.glassController.commitVisualTransform(); flush();
bounds = messages.filter(x => x.type === 'MAIN_TICKET_BOUNDS');
assert.equal(bounds.at(-1).top, .39);
assert.equal(bounds.at(-1).bottom, .8125, 'clips against the shell');
slotRect = {left: 20, top: 700, right: 380, bottom: 750};
listeners['win:resize'](); flush();
assert.deepEqual(messages.filter(x => x.type === 'MAIN_TICKET_BOUNDS').at(-1), {type:'MAIN_TICKET_BOUNDS',visible:false});
window.__onPlanetariumHostEnvelope({type:'MAIN_TICKET_SELECTION',payload:{pluginId:'focus',path:'main'}});
assert.deepEqual(charts, [], 'selection waits for a matching trusted snapshot');
window.__onPlanetariumHostEnvelope({type:'KERNEL_SNAPSHOT',payload:{plugins:[{
  id:'focus',displayName:'专注',state:'ACTIVE',homeEntries:[{title:'控制',routePath:'main',target:'MAIN_TICKET',chartId:'cygnus'}]
}]}});
assert.deepEqual(charts, ['cygnus']);
window.__onPlanetariumHostEnvelope({type:'MAIN_TICKET_SELECTION',payload:{pluginId:'focus',path:'main'}});
assert.deepEqual(charts, ['cygnus'], 'snapshot recomposition does not repeatedly reset the chart');
app.subTicket.isOpen = true;
registrations.at(-1).onSelect();
assert.equal(subClosed, 1, 'main ticket must close an open sub ticket even without a chart');
assert.deepEqual(messages.filter(x => x.type === 'OPEN_PLUGIN_ROUTE').at(-1), {type:'OPEN_PLUGIN_ROUTE',pluginId:'focus',path:'main'});
// Each unavailable state must block navigation and chart selection consistently.
const chartCountBeforeUnavailable = charts.length;
for (const state of ['DISABLED', 'QUARANTINED', 'DATA_LOCKED']) {
  window.__onPlanetariumHostEnvelope({type:'MAIN_TICKET_SELECTION',payload:{}});
  window.__onPlanetariumHostEnvelope({type:'KERNEL_SNAPSHOT',payload:{plugins:[{
    id:'focus',displayName:'专注',state,homeEntries:[{title:'控制',routePath:'main',target:'MAIN_TICKET',chartId:'blocked'}]
  }]}});
  window.__onPlanetariumHostEnvelope({type:'MAIN_TICKET_SELECTION',payload:{pluginId:'focus',path:'main'}});
  assert.equal(charts.length, chartCountBeforeUnavailable, `${state} cannot select a chart`);
  registrations.at(-1).onSelect();
  assert.deepEqual(messages.filter(x => x.type === 'OPEN_SECURITY_CENTER').at(-1), {type:'OPEN_SECURITY_CENTER',section:'RELIABILITY'});
}
slotRect = {left:20,top:200,right:380,bottom:700};
listeners['win:resize'](); flush();
assert.equal(messages.filter(x => x.type === 'MAIN_TICKET_BOUNDS').at(-1).visible, true);
window.innerWidth = 0;
listeners['win:resize'](); flush();
assert.deepEqual(messages.filter(x => x.type === 'MAIN_TICKET_BOUNDS').at(-1), {type:'MAIN_TICKET_BOUNDS',visible:false});
console.log('main-ticket bridge: geometry, clipping, change coalescing and navigation passed');
