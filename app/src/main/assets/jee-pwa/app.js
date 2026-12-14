/* ══════════════════════════════════════════
   JEE 99%ile Q-Bank · app.js  v2 (Focus Elite Offline Edition)
   Storage: On-device localStorage + Local Snapshots
   ══════════════════════════════════════════ */

const LS_KEY         = 'jee_qbank_v2';
const LS_BACKUPS_KEY = 'jee_qbank_v2_backups';
const MAX_LOCAL_BACKUPS = 10;
const SUBJECTS       = ['Physics', 'Chemistry', 'Mathematics'];
const OPT_LABELS     = ['A','B','C','D','E'];

// ─── STATE ───────────────────────────────────────────────────────────────────
let state = {
  subject: 'Physics',
  chapterIdx: null,
  filter: 'all',
  theme: 'dark',
  searchQuery: '',
  searchMode: false,
  showProgress: false,

  // Persisted data
  answers: {},
  bookmarks: [],
  chapterStats: {},

  // Timer/Mock
  mockActive: false,
  mockConfig: null,
  mockStartTs: null,
  mockInterval: null,
  mockQids: [],
};

// ─── STORAGE LAYER (100% LOCAL ON-DEVICE) ────────────────────────────────────

let saveTimer = null;
let lastSaveSerialized = '';

function sanitizePersistedPayload(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const answers = (raw.answers && typeof raw.answers === 'object' && !Array.isArray(raw.answers))
    ? raw.answers
    : {};
  const bookmarks = Array.isArray(raw.bookmarks) ? raw.bookmarks : [];
  const chapterStats = (raw.chapterStats && typeof raw.chapterStats === 'object' && !Array.isArray(raw.chapterStats))
    ? raw.chapterStats
    : {};
  const theme = raw.theme === 'light' ? 'light' : 'dark';
  return { answers, bookmarks, chapterStats, theme };
}

async function loadFromStorage() {
  try {
    const saved = localStorage.getItem(LS_KEY);
    if (saved) {
      const parsed = sanitizePersistedPayload(JSON.parse(saved));
      if (parsed) {
        state.answers      = parsed.answers;
        state.bookmarks    = parsed.bookmarks;
        state.chapterStats = parsed.chapterStats;
        state.theme        = parsed.theme;
        lastSaveSerialized = JSON.stringify(getPersistedData());
      }
    }
  } catch (e) {
    console.warn('[Storage] Failed reading local progress', e);
  }
}

function getPersistedData() {
  return {
    answers:      state.answers,
    bookmarks:    state.bookmarks,
    chapterStats: state.chapterStats,
    theme:        state.theme,
  };
}

function scheduleSave() {
  clearTimeout(saveTimer);
  saveTimer = setTimeout(doSave, 800);
}

async function doSave() {
  const data = getPersistedData();
  const serialized = JSON.stringify(data);
  if (serialized === lastSaveSerialized) return;

  showSaveIndicator('saving');
  try {
    localStorage.setItem(LS_KEY, serialized);
    lastSaveSerialized = serialized;
    updateLocalStorageStatus();
    showSaveIndicator('saved', '✓ Saved on device');
  } catch (e) {
    console.warn('[Storage] Local save failed', e);
    showSaveIndicator('saved', 'Storage full — clear old backups');
  }
}

// ─── SAVE INDICATOR ───────────────────────────────────────────────────────────
let saveHideTimer;
function showSaveIndicator(type, text) {
  const el   = document.getElementById('save-indicator');
  const dot  = document.getElementById('save-dot');
  const txt  = document.getElementById('save-text');
  if (!el) return;
  el.className = 'save-indicator show ' + type;
  if (dot) dot.className = 'save-dot' + (type === 'saving' ? ' spin' : '');
  if (txt) txt.textContent = text || (type === 'saving' ? 'Saving…' : '✓ Saved');
  clearTimeout(saveHideTimer);
  if (type !== 'saving') {
    saveHideTimer = setTimeout(() => el.classList.remove('show'), 2500);
  }
}

// ─── LOCAL STORAGE STATUS & SNAPSHOT BACKUPS ─────────────────────────────────
function updateLocalStorageStatus() {
  const dot        = document.getElementById('server-dot');
  const text       = document.getElementById('server-status-text');
  const pathEl     = document.getElementById('server-path');
  const backupBtn  = document.getElementById('backup-btn');
  const backupsBtn = document.getElementById('backups-btn');
  const answeredCount = Object.keys(state.answers || {}).length;

  if (dot)  dot.className = 'server-dot online';
  if (text) text.textContent = `On-device offline storage · ${answeredCount} answers saved`;
  if (pathEl) pathEl.textContent = 'Stored locally in Focus Elite';
  if (backupBtn)  backupBtn.style.display = '';
  if (backupsBtn) backupsBtn.style.display = '';
}

function readLocalBackups() {
  try {
    const raw = localStorage.getItem(LS_BACKUPS_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed : [];
  } catch (e) {
    return [];
  }
}

function writeLocalBackups(list) {
  localStorage.setItem(LS_BACKUPS_KEY, JSON.stringify(list.slice(0, MAX_LOCAL_BACKUPS)));
}

function escapeHtmlAttr(str) {
  return String(str).replace(/&/g, '&amp;').replace(/"/g, '&quot;').replace(/'/g, '&#39;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}

async function manualBackup() {
  try {
    await doSave();
    const payload = getPersistedData();
    const serialized = JSON.stringify(payload);
    const now = new Date();
    const id = 'snap_' + now.getTime();
    const label = now.toLocaleString();
    const backups = readLocalBackups();
    backups.unshift({
      id,
      name: label,
      size: serialized.length,
      answeredCount: Object.keys(payload.answers || {}).length,
      data: payload,
    });
    writeLocalBackups(backups);
    toast('📦 Local snapshot saved!');
  } catch (e) {
    toast('Snapshot save failed (storage quota reached)');
  }
}

async function showBackups() {
  try {
    const backups = readLocalBackups();
    const list = document.getElementById('backups-list');
    if (!list) return;
    if (backups.length === 0) {
      list.innerHTML = '<div style="color:var(--text3);font-size:0.85rem;padding:12px 0">No local snapshots yet. Tap "Backup" to create one.</div>';
    } else {
      list.innerHTML = backups.map(b => {
        const kb = ((b.size || 0) / 1024).toFixed(1);
        const safeName = escapeHtmlAttr(b.name || b.id);
        const safeId = escapeHtmlAttr(b.id);
        const ans = typeof b.answeredCount === 'number' ? ` · ${b.answeredCount} answers` : '';
        return `<div style="display:flex;align-items:center;gap:10px;padding:10px 0;border-bottom:1px solid var(--border)">
          <div style="flex:1">
            <div style="font-size:0.82rem;color:var(--text)">${safeName}</div>
            <div style="font-size:0.72rem;color:var(--text3)">${kb} KB${ans}</div>
          </div>
          <button class="btn btn-xs" onclick="restoreBackup('${safeId}')">Restore</button>
        </div>`;
      }).join('');
    }
    document.getElementById('backups-modal').classList.add('open');
  } catch (e) {
    toast('Unable to open local snapshots');
  }
}

async function restoreBackup(backupId) {
  const backups = readLocalBackups();
  const target = backups.find(b => b.id === backupId);
  if (!target) {
    toast('Snapshot not found');
    return;
  }
  const clean = sanitizePersistedPayload(target.data);
  if (!clean) {
    toast('Snapshot is invalid and was not applied');
    return;
  }
  if (!confirm(`Restore snapshot from "${target.name}"?\nThis will replace your current local practice progress.`)) return;
  try {
    state.answers      = clean.answers;
    state.bookmarks    = clean.bookmarks;
    state.chapterStats = clean.chapterStats;
    state.theme        = clean.theme;
    const serialized = JSON.stringify(getPersistedData());
    localStorage.setItem(LS_KEY, serialized);
    lastSaveSerialized = serialized;
    document.getElementById('backups-modal').classList.remove('open');
    applyTheme();
    updateLocalStorageStatus();
    buildChapterList(state.subject);
    updateSidebarFooter();
    if (state.chapterIdx !== null) renderChapter(); else showWelcome();
    toast('✓ Progress restored!');
  } catch (e) {
    toast('Restore failed');
  }
}

// ─── BOOT ────────────────────────────────────────────────────────────────────
async function boot() {
  await loadFromStorage();
  updateLocalStorageStatus();
  applyTheme();
  buildChapterList('Physics');
  updateSidebarFooter();
  showWelcome();
  setupSwipeGesture();
  registerSW();
  setupInstallPrompt();
  document.getElementById('global-search').addEventListener('input', e => handleSearch(e.target.value));
  document.addEventListener('keydown', onKeyDown);
  window.addEventListener('resize', onResize);
  window.addEventListener('online', () => retryOfflineDiagrams(true));
  onResize();
}

function toggleMobileSearch(forceOpen) {
  const wrap = document.getElementById('header-search-wrap');
  const btn = document.getElementById('search-toggle-btn');
  const input = document.getElementById('global-search');
  if (!wrap) return;
  const shouldOpen = typeof forceOpen === 'boolean' ? forceOpen : !wrap.classList.contains('mobile-open');
  wrap.classList.toggle('mobile-open', shouldOpen);
  if (btn) btn.classList.toggle('active', shouldOpen);
  if (shouldOpen && input) {
    setTimeout(() => input.focus(), 40);
  } else if (!shouldOpen && input && !input.value.trim()) {
    input.blur();
  }
}

// ─── THEME ───────────────────────────────────────────────────────────────────
function applyTheme() {
  document.documentElement.setAttribute('data-theme', state.theme);
  const btn = document.getElementById('theme-btn');
  if (btn) btn.textContent = state.theme === 'dark' ? '☀' : '🌙';
}
function toggleTheme() {
  state.theme = state.theme === 'dark' ? 'light' : 'dark';
  applyTheme(); scheduleSave();
}

// ─── CHAPTER LIST ─────────────────────────────────────────────────────────────
function buildChapterList(subject) {
  state.subject = subject;
  document.querySelectorAll('.stab').forEach(t =>
    t.classList.toggle('active', t.dataset.sub === subject)
  );
  const list  = document.getElementById('chapter-list');
  const query = (document.getElementById('sidebar-search')?.value || '').toLowerCase();
  list.innerHTML = '';

  const subFillMap = { Physics:'fill-p', Chemistry:'fill-c', Mathematics:'fill-m' };

  JEE_DATA[subject].forEach((ch, i) => {
    if (query && !ch.name.toLowerCase().includes(query)) return;
    const total    = ch.qs.length;
    const attempted= ch.qs.filter(q => state.answers[q.id]).length;
    const pct      = total > 0 ? Math.round(attempted / total * 100) : 0;

    const el = document.createElement('div');
    el.className = 'chapter-item' + (state.chapterIdx === i && state.subject === subject ? ' active' : '');
    el.dataset.sub = subject;
    el.innerHTML = `
      <div class="ch-info">
        <div class="ch-name">${ch.name}</div>
        <div class="ch-progress-row">
          <div class="ch-progress-mini">
            <div class="ch-progress-fill ${subFillMap[subject]}" style="width:${pct}%"></div>
          </div>
          <span class="ch-pct">${pct}%</span>
        </div>
      </div>
      <span class="ch-badge">${ch.qs.length}</span>`;
    el.addEventListener('click', () => loadChapter(subject, i));
    list.appendChild(el);
  });
}

function switchSubject(sub) {
  state.subject = sub; state.chapterIdx = null;
  buildChapterList(sub);
}

// ─── LOAD CHAPTER ─────────────────────────────────────────────────────────────
function loadChapter(subject, idx) {
  stopChapterTimer();
  state.subject    = subject;
  state.chapterIdx = idx;
  state.filter     = 'all';
  state.searchMode = false;
  state.showProgress = false;
  document.getElementById('global-search').value = '';
  document.querySelectorAll('.stab').forEach(t =>
    t.classList.toggle('active', t.dataset.sub === subject)
  );
  buildChapterList(subject);
  renderChapter();
  if (window.innerWidth <= 768) closeSidebar();
}

// ─── RENDER CHAPTER ───────────────────────────────────────────────────────────
function renderChapter() {
  if (state.chapterIdx === null) return;
  const ch       = JEE_DATA[state.subject][state.chapterIdx];
  const key      = state.subject + '/' + ch.name;
  const qs       = applyFilter(ch.qs);
  const total    = ch.qs.length;
  const attempted= ch.qs.filter(q => state.answers[q.id]).length;
  const correct  = ch.qs.filter(q => state.answers[q.id]?.correct).length;
  const cs       = state.chapterStats[key] || {};
  const timeStr  = fmtTime(Math.round((cs.time_ms || 0) / 1000));

  let html = `
  <div class="ch-header">
    <div class="ch-header-left">
      <div class="ch-header-title">${ch.name}</div>
      <div class="ch-header-meta" id="ch-meta">${state.subject} · ${total} Qs · ${attempted} attempted · ${correct} correct · ⏱ ${timeStr}</div>
    </div>
    <div class="ch-header-actions">
      <button class="btn btn-sm" onclick="resetChapter()">↺ Reset</button>
      <button class="btn btn-sm" onclick="revealAll()">Show All</button>
    </div>
  </div>

  <div class="filter-bar">
    ${['all','mcq','numerical','bookmarked','unanswered'].map(f =>
      `<button class="filter-chip${state.filter===f?' active':''}" onclick="setFilter('${f}')">${
        {all:'All',mcq:'MCQ',numerical:'Numerical',bookmarked:'★ Saved',unanswered:'Unattempted'}[f]
      }</button>`
    ).join('')}
  </div>

  <div class="stats-strip">
    <div class="sstat blue"><div class="sstat-val">${total}</div><div class="sstat-lbl">Total</div></div>
    <div class="sstat green"><div class="sstat-val" id="ss-correct">${correct}</div><div class="sstat-lbl">Correct</div></div>
    <div class="sstat red"><div class="sstat-val" id="ss-wrong">${attempted-correct}</div><div class="sstat-lbl">Wrong</div></div>
    <div class="sstat gold"><div class="sstat-val" id="ss-remain">${total-attempted}</div><div class="sstat-lbl">Left</div></div>
    <div class="sstat"><div class="sstat-val" id="ss-acc">${attempted>0?Math.round(correct/attempted*100):0}%</div><div class="sstat-lbl">Accuracy</div></div>
  </div>

  <div class="questions-wrap fade-in" id="questions-wrap">
  ${qs.length === 0
    ? `<div style="text-align:center;color:var(--text3);padding:40px;font-size:0.9rem">No questions match this filter.</div>`
    : qs.map((q, i) => buildQuestionCard(q, i + 1, state.subject)).join('')
  }
  </div>`;

  const main = document.getElementById('main-panel');
  main.innerHTML = html;
  main.scrollTop = 0;
  typesetMath(main);
  startChapterTimer();
}

// ─── QUESTION CARD ────────────────────────────────────────────────────────────
function buildQuestionCard(q, num, subject) {
  const ans         = state.answers[q.id];
  const isBookmarked= state.bookmarks.includes(q.id);
  const cardClass   = ans ? (ans.correct ? 'answered-correct' : 'answered-wrong') : '';
  const typeCls     = q.type === 'singleCorrect' ? 'mcq' : 'num';
  const typeLabel   = q.type === 'singleCorrect' ? 'MCQ' : 'Numerical';
  const statusIcon  = ans
    ? (ans.correct ? '<span class="q-status-icon">✓</span>' : '<span class="q-status-icon" style="color:var(--red)">✗</span>')
    : '';

  // Find chapter name for this question
  let chName = '';
  for (const chapters of Object.values(JEE_DATA))
    for (const ch of chapters)
      if (ch.qs.some(x => x.id === q.id)) { chName = ch.name; break; }

  const esc = s => String(s).replace(/'/g,"&#39;").replace(/"/g,'&quot;');

  let optsHtml = '';
  if (q.type === 'singleCorrect' && q.opts?.length) {
    optsHtml = '<div class="opts-grid">';
    q.opts.forEach((opt, oi) => {
      let cls = '';
      if (ans) {
        if (opt.id === q.correct)    cls = 'correct locked';
        else if (opt.id === ans.sel) cls = 'wrong-sel locked';
        else cls = 'locked';
      }
      optsHtml += `<div class="opt-item ${cls}" onclick="selectOpt('${q.id}','${opt.id}','${q.correct}','${subject}','${esc(chName)}')">
        <span class="opt-key">${OPT_LABELS[oi]}</span>
        <span class="opt-text" data-raw-tex="${esc(opt.text || '')}">${prepareQuestionHtml(opt.text || '')}</span>
      </div>`;
    });
    optsHtml += '</div>';
  } else if (q.type === 'numerical') {
    const numCls = ans ? (ans.correct ? 'correct' : 'wrong') : '';
    optsHtml = `<div class="num-wrap">
      <input class="num-input ${numCls}" id="num-${q.id}" type="text"
        placeholder="Enter answer…"
        ${ans ? `value="${esc(String(ans.sel))}" readonly` : ''}
        onkeydown="if(event.key==='Enter')submitNum('${q.id}','${esc(String(q.ans))}','${subject}','${esc(chName)}')"/>
      ${!ans ? `<button class="btn btn-sm btn-primary" onclick="submitNum('${q.id}','${esc(String(q.ans))}','${subject}','${esc(chName)}')">Submit</button>` : ''}
    </div>`;
  }

  let flashHtml = '';
  if (ans) {
    let correctText = String(q.ans);
    if (q.type === 'singleCorrect') {
      const co = q.opts?.find(o => o.id === q.correct);
      correctText = co ? co.text : String(q.ans);
    }
    flashHtml = `<div class="result-flash ${ans.correct ? 'show-correct' : 'show-wrong'}">
      ${ans.correct ? '✓ Correct!' : `✗ Wrong — Answer: ${prepareQuestionHtml(correctText)}`}
    </div>`;
  } else {
    flashHtml = `<div class="result-flash" id="flash-${q.id}"></div>`;
  }

  return `<div class="q-card ${cardClass}" id="qcard-${q.id}">
    <div class="q-card-top">
      <span class="q-num">Q${num}</span>
      <span class="q-type-pill ${typeCls}">${typeLabel}</span>
      ${statusIcon}
      <button class="q-bookmark-btn${isBookmarked?' bookmarked':''}" onclick="toggleBookmark('${q.id}')">${isBookmarked?'★':'☆'}</button>
    </div>
    <div class="q-body">
      <div class="q-text" data-raw-tex="${esc(q.html || '')}">${prepareQuestionHtml(q.html || '')}</div>
      ${optsHtml}
    </div>
    ${flashHtml}
    <div class="q-actions">
      <button class="btn btn-sm" onclick="toggleSol('${q.id}')">💡 Solution</button>
    </div>
    <div class="sol-box${ans?' open':''}" id="sol-${q.id}">
      <div class="sol-label">✦ Solution</div>
      <div class="sol-text" data-raw-tex="${esc(q.sol || 'Solution not available.')}">${prepareQuestionHtml(q.sol || 'Solution not available.')}</div>
    </div>
  </div>`;
}

// ─── ANSWER LOGIC ─────────────────────────────────────────────────────────────
function selectOpt(qid, optId, correctId, subject, chName) {
  if (state.answers[qid]) return;
  const isCorrect = optId === correctId;
  recordAnswer(qid, optId, isCorrect, subject, chName);

  const card = document.getElementById('qcard-' + qid);
  if (!card) return;
  card.classList.add(isCorrect ? 'answered-correct' : 'answered-wrong');
  card.querySelectorAll('.opt-item').forEach(el => el.classList.add('locked'));

  const q = findQ(qid);
  if (q) {
    q.opts.forEach((opt, oi) => {
      const el = card.querySelectorAll('.opt-item')[oi];
      if (!el) return;
      if (opt.id === correctId)   el.classList.add('correct');
      else if (opt.id === optId)  el.classList.add('wrong-sel');
    });
  }
  const correctText = q?.opts?.find(o => o.id === q.correct)?.text || q?.ans || '';
  showFlash(card, isCorrect, correctText);
  openSol(qid);
  refreshStatsStrip(subject, chName);
  buildChapterList(subject);
  updateSidebarFooter();
  scheduleSave();
  if (state.mockActive) updateTimerScore();
}

function submitNum(qid, ans, subject, chName) {
  const inp = document.getElementById('num-' + qid);
  if (!inp || state.answers[qid]) return;
  const val = inp.value.trim();
  if (!val) { toast('Please enter an answer'); return; }
  const isCorrect = Math.abs(parseFloat(val) - parseFloat(ans)) < 0.01 || val === String(ans);
  recordAnswer(qid, val, isCorrect, subject, chName);

  inp.classList.add(isCorrect ? 'correct' : 'wrong');
  inp.readOnly = true;
  inp.nextElementSibling?.remove();

  const card = document.getElementById('qcard-' + qid);
  if (card) {
    card.classList.add(isCorrect ? 'answered-correct' : 'answered-wrong');
    showFlash(card, isCorrect, ans);
  }
  openSol(qid);
  refreshStatsStrip(subject, chName);
  buildChapterList(subject);
  updateSidebarFooter();
  scheduleSave();
  if (state.mockActive) updateTimerScore();
}

function recordAnswer(qid, sel, correct, subject, chName) {
  state.answers[qid] = { sel, correct, ts: Date.now() };
  const key = subject + '/' + chName;
  if (!state.chapterStats[key]) state.chapterStats[key] = { attempts:0, correct:0, time_ms:0 };
  state.chapterStats[key].attempts++;
  if (correct) state.chapterStats[key].correct++;
}

function showFlash(card, isCorrect, correctText) {
  const f = card.querySelector('.result-flash');
  if (!f) return;
  f.className = 'result-flash ' + (isCorrect ? 'show-correct' : 'show-wrong');
  f.innerHTML = isCorrect ? '✓ Correct!' : `✗ Wrong — Answer: ${prepareQuestionHtml(correctText)}`;
  typesetMath(f);
}

function openSol(qid) {
  const s = document.getElementById('sol-' + qid);
  if (s) { s.classList.add('open'); typesetMath(s); }
}

function toggleSol(qid) {
  const s = document.getElementById('sol-' + qid);
  if (!s) return;
  s.classList.toggle('open');
  if (s.classList.contains('open')) typesetMath(s);
}

function toggleBookmark(qid) {
  const idx = state.bookmarks.indexOf(qid);
  if (idx === -1) state.bookmarks.push(qid);
  else state.bookmarks.splice(idx, 1);
  const btn = document.querySelector(`#qcard-${qid} .q-bookmark-btn`);
  if (btn) {
    const on = state.bookmarks.includes(qid);
    btn.classList.toggle('bookmarked', on);
    btn.textContent = on ? '★' : '☆';
  }
  scheduleSave();
  toast(state.bookmarks.includes(qid) ? '★ Bookmarked' : 'Bookmark removed');
}

function findQ(qid) {
  for (const chapters of Object.values(JEE_DATA))
    for (const ch of chapters)
      for (const q of ch.qs)
        if (q.id === qid) return q;
  return null;
}

// ─── FILTER / RESET / REVEAL ──────────────────────────────────────────────────
function applyFilter(qs) {
  return qs.filter(q => {
    if (state.filter === 'mcq')        return q.type === 'singleCorrect';
    if (state.filter === 'numerical')  return q.type === 'numerical';
    if (state.filter === 'bookmarked') return state.bookmarks.includes(q.id);
    if (state.filter === 'unanswered') return !state.answers[q.id];
    return true;
  });
}
function setFilter(f) { state.filter = f; renderChapter(); }

function resetChapter() {
  if (state.chapterIdx === null) return;
  const ch = JEE_DATA[state.subject][state.chapterIdx];
  if (!confirm(`Reset progress for "${ch.name}"?`)) return;
  ch.qs.forEach(q => delete state.answers[q.id]);
  delete state.chapterStats[state.subject + '/' + ch.name];
  scheduleSave();
  buildChapterList(state.subject);
  updateSidebarFooter();
  renderChapter();
  toast('Chapter reset');
}

function revealAll() {
  if (state.chapterIdx === null) return;
  const ch = JEE_DATA[state.subject][state.chapterIdx];
  ch.qs.forEach(q => {
    if (!state.answers[q.id])
      state.answers[q.id] = { sel: q.correct || q.ans, correct: true, revealed: true, ts: Date.now() };
  });
  scheduleSave(); renderChapter();
}

// ─── STATS STRIP ──────────────────────────────────────────────────────────────
function refreshStatsStrip(subject, chName) {
  if (state.chapterIdx === null) return;
  const ch = JEE_DATA[subject || state.subject][state.chapterIdx];
  const total    = ch.qs.length;
  const attempted= ch.qs.filter(q => state.answers[q.id]).length;
  const correct  = ch.qs.filter(q => state.answers[q.id]?.correct).length;
  const set = (id, v) => { const el = document.getElementById(id); if (el) el.textContent = v; };
  set('ss-correct', correct);
  set('ss-wrong',   attempted - correct);
  set('ss-remain',  total - attempted);
  set('ss-acc',     attempted > 0 ? Math.round(correct/attempted*100) + '%' : '0%');
  const key = (subject||state.subject) + '/' + ch.name;
  const cs = state.chapterStats[key] || {};
  const meta = document.getElementById('ch-meta');
  if (meta) meta.textContent = `${subject||state.subject} · ${total} Qs · ${attempted} attempted · ${correct} correct · ⏱ ${fmtTime(Math.round((cs.time_ms||0)/1000))}`;
}

function updateSidebarFooter() {
  const allQs  = Object.values(JEE_DATA).flatMap(s => s.flatMap(c => c.qs));
  const total  = allQs.length;
  const ans    = allQs.filter(q => state.answers[q.id]).length;
  const pct    = Math.round(ans / total * 100);
  const fill   = document.getElementById('global-fill');
  const text   = document.getElementById('global-text');
  if (fill) fill.style.width = pct + '%';
  if (text) text.textContent = `${ans} / ${total} (${pct}%)`;
}

// ─── CHAPTER TIMER ────────────────────────────────────────────────────────────
let chTimerInterval = null, chTimerStart = null, curChKey = null;

function startChapterTimer() {
  stopChapterTimer();
  if (state.chapterIdx === null) return;
  const ch = JEE_DATA[state.subject][state.chapterIdx];
  curChKey = state.subject + '/' + ch.name;
  chTimerStart = Date.now();
}

function stopChapterTimer() {
  if (curChKey && chTimerStart) {
    const elapsed = Date.now() - chTimerStart;
    if (!state.chapterStats[curChKey]) state.chapterStats[curChKey] = { attempts:0, correct:0, time_ms:0 };
    state.chapterStats[curChKey].time_ms += elapsed;
    scheduleSave();
  }
  chTimerStart = null; curChKey = null;
}

window.addEventListener('beforeunload', stopChapterTimer);
document.addEventListener('visibilitychange', () => {
  if (document.hidden) stopChapterTimer();
  else if (state.chapterIdx !== null) startChapterTimer();
});

// ─── SEARCH ───────────────────────────────────────────────────────────────────
let searchTimeout;
function handleSearch(val) {
  clearTimeout(searchTimeout);
  const q = val.trim();
  if (!q) {
    state.searchMode = false;
    if (state.chapterIdx !== null && !state.showProgress) renderChapter();
    else if (state.showProgress) renderProgressPage();
    else showWelcome();
    return;
  }
  state.searchMode = true; state.searchQuery = q;
  searchTimeout = setTimeout(renderSearch, 220);
}

function renderSearch() {
  const q = state.searchQuery.toLowerCase();
  const results = [];
  outer: for (const [sub, chapters] of Object.entries(JEE_DATA))
    for (const ch of chapters)
      for (const question of ch.qs) {
        if (question.html.replace(/<[^>]*>/g,'').toLowerCase().includes(q))
          results.push({ sub, chName: ch.name, q: question });
        if (results.length >= 60) break outer;
      }

  const subColors = { Physics:'var(--accent-p)', Chemistry:'var(--accent-c)', Mathematics:'var(--accent-m)' };
  let html = `<div class="search-panel fade-in">
    <div class="search-header">${results.length === 0 ? 'No results' : `${results.length}${results.length===60?'+':''} results for "<strong>${state.searchQuery}</strong>"`}</div>`;

  results.forEach(r => {
    const preview = stripLatexPreview(r.q.html).substring(0, 130);
    const ans = state.answers[r.q.id];
    html += `<div class="sr-item" onclick="gotoResult('${r.sub}','${r.chName.replace(/'/g,"&#39;")}','${r.q.id}')">
      <div class="sr-q">${ans?(ans.correct?'✓ ':'✗ '):''}${preview}${preview.length===130?'…':''}</div>
      <div class="sr-meta">
        <span class="sr-subject" style="color:${subColors[r.sub]}">${r.sub}</span>
        <span>·</span><span>${r.chName}</span>
        <span>·</span><span>${r.q.type==='singleCorrect'?'MCQ':'Numerical'}</span>
      </div>
    </div>`;
  });
  html += '</div>';
  document.getElementById('main-panel').innerHTML = html;
}

function gotoResult(sub, chName, qid) {
  document.getElementById('global-search').value = '';
  state.searchMode = false;
  const idx = JEE_DATA[sub].findIndex(c => c.name === chName);
  if (idx === -1) return;
  document.querySelectorAll('.stab').forEach(t => t.classList.toggle('active', t.dataset.sub === sub));
  buildChapterList(sub);
  loadChapter(sub, idx);
  setTimeout(() => document.getElementById('qcard-'+qid)?.scrollIntoView({behavior:'smooth',block:'center'}), 350);
}

// ─── MOCK TEST ─────────────────────────────────────────────────────────────────
function openMockModal() {
  document.getElementById('mock-modal').classList.add('open');
  document.getElementById('mock-subject').value = state.subject;
  populateMockChapters();
}
function closeMockModal() { document.getElementById('mock-modal').classList.remove('open'); }

function populateMockChapters() {
  const sub   = document.getElementById('mock-subject').value;
  const chSel = document.getElementById('mock-chapter');
  chSel.innerHTML = '<option value="all">All Chapters</option>';
  JEE_DATA[sub].forEach((ch, i) => { chSel.innerHTML += `<option value="${i}">${ch.name}</option>`; });
}

function startMock() {
  const sub      = document.getElementById('mock-subject').value;
  const chVal    = document.getElementById('mock-chapter').value;
  const duration = parseInt(document.getElementById('mock-duration').value) || 30;
  const count    = parseInt(document.getElementById('mock-count').value) || 20;

  let pool = chVal === 'all'
    ? JEE_DATA[sub].flatMap(ch => ch.qs.filter(q => !state.answers[q.id]))
    : JEE_DATA[sub][parseInt(chVal)].qs.filter(q => !state.answers[q.id]);

  if (pool.length === 0) { toast('No unattempted questions!'); return; }
  pool = shuffle(pool).slice(0, Math.min(count, pool.length));
  state.mockActive = true;
  state.mockQids   = pool.map(q => q.id);
  state.mockConfig = { sub, duration_min: duration, count: pool.length };
  state.mockStartTs = Date.now();
  closeMockModal();
  renderMock(sub, pool);
}

function renderMock(sub, questions) {
  const dur_ms = state.mockConfig.duration_min * 60 * 1000;
  let html = `<div class="timer-banner" id="timer-banner">
    <span class="timer-label">⏱ Mock Test</span>
    <span class="timer-display" id="timer-display">--:--</span>
    <span style="flex:1"></span>
    <span class="timer-score" id="timer-score">Score: <b>0</b> / ${questions.length}</span>
    <button class="btn btn-sm btn-danger" style="margin-left:8px" onclick="endMock()">End</button>
  </div><div class="questions-wrap fade-in">`;

  questions.forEach((q, i) => { html += buildQuestionCard(q, i+1, sub); });
  html += '</div>';
  const main = document.getElementById('main-panel');
  main.innerHTML = html; main.scrollTop = 0;
  typesetMath(main);

  if (state.mockInterval) clearInterval(state.mockInterval);
  state.mockInterval = setInterval(() => {
    const remaining = dur_ms - (Date.now() - state.mockStartTs);
    if (remaining <= 0) { endMock(true); return; }
    const mins = Math.floor(remaining / 60000);
    const secs = Math.floor((remaining % 60000) / 1000);
    const display = document.getElementById('timer-display');
    if (display) {
      display.textContent = `${String(mins).padStart(2,'0')}:${String(secs).padStart(2,'0')}`;
      display.className = 'timer-display' + (remaining < 60000 ? ' danger' : remaining < 300000 ? ' warning' : '');
    }
  }, 1000);
}

function updateTimerScore() {
  const score = state.mockQids.filter(id => state.answers[id]?.correct).length;
  const el = document.getElementById('timer-score');
  if (el) el.innerHTML = `Score: <b>${score}</b> / ${state.mockQids.length}`;
}

function endMock(timeout = false) {
  if (state.mockInterval) { clearInterval(state.mockInterval); state.mockInterval = null; }
  state.mockActive = false;
  const elapsed_s = Math.round((Date.now() - state.mockStartTs) / 1000);
  const score  = state.mockQids.filter(id => state.answers[id]?.correct).length;
  const total  = state.mockQids.length;
  const wrong  = state.mockQids.filter(id => state.answers[id] && !state.answers[id].correct).length;
  const skip   = state.mockQids.filter(id => !state.answers[id]).length;
  const mins   = Math.floor(elapsed_s/60), secs = elapsed_s%60;

  document.getElementById('main-panel').innerHTML = `<div class="welcome fade-in">
    <div style="font-size:2.5rem">${timeout?'⏰':'🎉'}</div>
    <div class="welcome-title">${timeout?"Time's Up!":'Mock Complete'}</div>
    <div class="welcome-sub">${state.mockConfig?.sub} · ${total} Questions · ${mins}m ${secs}s</div>
    <div style="display:grid;grid-template-columns:repeat(4,1fr);gap:10px;margin-top:20px;max-width:500px;width:100%">
      <div class="wc"><div class="wc-num" style="color:var(--green)">${score}</div><div class="wc-lbl">Correct</div></div>
      <div class="wc"><div class="wc-num" style="color:var(--red)">${wrong}</div><div class="wc-lbl">Wrong</div></div>
      <div class="wc"><div class="wc-num" style="color:var(--text3)">${skip}</div><div class="wc-lbl">Skipped</div></div>
      <div class="wc"><div class="wc-num" style="color:var(--gold)">${total>0?Math.round(score/total*100):0}%</div><div class="wc-lbl">Score</div></div>
    </div>
    <button class="btn btn-primary" style="margin-top:20px" onclick="showWelcome()">← Back</button>
  </div>`;
  scheduleSave();
}

// ─── PROGRESS PAGE ────────────────────────────────────────────────────────────
function renderProgressPage() {
  state.showProgress = true;
  stopChapterTimer();

  const rows = [];
  for (const [sub, chapters] of Object.entries(JEE_DATA)) {
    for (const ch of chapters) {
      const key      = sub + '/' + ch.name;
      const cs       = state.chapterStats[key] || {};
      const total    = ch.qs.length;
      const attempted= ch.qs.filter(q => state.answers[q.id]).length;
      const correct  = ch.qs.filter(q => state.answers[q.id]?.correct).length;
      const time_s   = Math.round((cs.time_ms||0)/1000);
      if (attempted === 0 && time_s === 0) continue;
      rows.push({ sub, chName:ch.name, total, attempted, correct, time_s });
    }
  }

  const allQs    = Object.values(JEE_DATA).flatMap(s => s.flatMap(c => c.qs));
  const gAns     = allQs.filter(q => state.answers[q.id]).length;
  const gCorrect = allQs.filter(q => state.answers[q.id]?.correct).length;
  const gTime    = Object.values(state.chapterStats).reduce((a,c) => a+(c.time_ms||0), 0);
  const subColors= { Physics:'var(--accent-p)', Chemistry:'var(--accent-c)', Mathematics:'var(--accent-m)' };

  const tableRows = rows.sort((a,b)=>b.attempted-a.attempted).map(r => {
    const pct = r.total>0?Math.round(r.attempted/r.total*100):0;
    const acc = r.attempted>0?Math.round(r.correct/r.attempted*100):0;
    const color = subColors[r.sub];
    return `<tr onclick="loadChapter('${r.sub}',${JEE_DATA[r.sub].findIndex(c=>c.name===r.chName)})" style="cursor:pointer">
      <td><span style="color:${color};font-weight:700;font-size:0.7rem">${r.sub.slice(0,4).toUpperCase()}</span></td>
      <td style="color:var(--text);font-weight:500">${r.chName}</td>
      <td><span style="font-family:var(--mono)">${r.attempted}/${r.total}</span>
        <div class="pg-mini-bar" style="margin-top:4px"><div class="pg-mini-fill" style="width:${pct}%;background:${color}"></div></div></td>
      <td style="font-family:var(--mono);font-weight:700;color:${acc>=70?'var(--green)':acc>=40?'var(--gold)':'var(--red)'}">${acc}%</td>
      <td style="font-family:var(--mono);color:var(--text3)">${fmtTime(r.time_s)}</td>
    </tr>`;
  }).join('');

  document.getElementById('main-panel').innerHTML = `<div class="progress-page fade-in">
    <div class="pg-title">📊 Your Progress</div>
    <div class="stats-strip" style="margin-bottom:16px;border-radius:var(--radius)">
      <div class="sstat blue"><div class="sstat-val">${gAns}</div><div class="sstat-lbl">Attempted</div></div>
      <div class="sstat green"><div class="sstat-val">${gCorrect}</div><div class="sstat-lbl">Correct</div></div>
      <div class="sstat red"><div class="sstat-val">${gAns-gCorrect}</div><div class="sstat-lbl">Wrong</div></div>
      <div class="sstat gold"><div class="sstat-val">${gAns>0?Math.round(gCorrect/gAns*100):0}%</div><div class="sstat-lbl">Accuracy</div></div>
      <div class="sstat"><div class="sstat-val">${fmtTime(Math.round(gTime/1000))}</div><div class="sstat-lbl">Time</div></div>
    </div>
    <div class="pg-actions">
      <button class="btn btn-primary" onclick="exportPDF()">📄 Export PDF</button>
      <button class="btn btn-danger" onclick="clearAllProgress()">🗑 Reset All</button>
    </div>
    <div class="pg-section">
      <div class="pg-section-title">Chapter Breakdown — ${rows.length} chapters active</div>
      ${rows.length===0
        ? '<div style="color:var(--text3);padding:20px 0;font-size:0.85rem">No activity yet. Start solving!</div>'
        : `<table class="pg-table">
            <thead><tr><th>Sub</th><th>Chapter</th><th>Progress</th><th>Accuracy</th><th>Time</th></tr></thead>
            <tbody>${tableRows}</tbody>
           </table>`
      }
    </div>
  </div>`;
}

function clearAllProgress() {
  if (!confirm('Reset ALL progress? This cannot be undone.')) return;
  state.answers = {}; state.bookmarks = []; state.chapterStats = {};
  scheduleSave();
  buildChapterList(state.subject);
  updateSidebarFooter();
  renderProgressPage();
  toast('Progress cleared');
}

// ─── PDF EXPORT ───────────────────────────────────────────────────────────────
function exportPDF() {
  const allQs  = Object.values(JEE_DATA).flatMap(s => s.flatMap(c => c.qs));
  const gAns   = allQs.filter(q => state.answers[q.id]).length;
  const gCor   = allQs.filter(q => state.answers[q.id]?.correct).length;
  const gTime  = Object.values(state.chapterStats).reduce((a,c)=>a+(c.time_ms||0),0);
  const date   = new Date().toLocaleDateString('en-IN',{day:'2-digit',month:'short',year:'numeric'});
  const rows   = [];
  for (const [sub,chapters] of Object.entries(JEE_DATA))
    for (const ch of chapters) {
      const key=sub+'/'+ch.name, cs=state.chapterStats[key]||{};
      const att=ch.qs.filter(q=>state.answers[q.id]).length;
      if (att===0) continue;
      const cor=ch.qs.filter(q=>state.answers[q.id]?.correct).length;
      rows.push({sub,chName:ch.name,total:ch.qs.length,att,cor,time_s:Math.round((cs.time_ms||0)/1000)});
    }

  const colors={Physics:'#6c8eff',Chemistry:'#ff6b9d',Mathematics:'#00d4aa'};
  const trs=rows.sort((a,b)=>b.att-a.att).map(r=>{
    const acc=r.att>0?Math.round(r.cor/r.att*100):0;
    return `<tr><td style="color:${colors[r.sub]};font-weight:700">${r.sub.slice(0,4)}</td><td>${r.chName}</td>
      <td>${r.att}/${r.total} (${Math.round(r.att/r.total*100)}%)</td>
      <td style="color:${acc>=70?'#00a870':acc>=40?'#e6952a':'#e05270'};font-weight:700">${acc}%</td>
      <td>${r.cor}</td><td>${r.att-r.cor}</td><td>${fmtTime(r.time_s)}</td></tr>`;
  }).join('');

  const win=window.open('','_blank');
  win.document.write(`<!DOCTYPE html><html><head><title>JEE Progress Report</title>
  <style>body{font-family:'Segoe UI',sans-serif;padding:32px;color:#1a1d2e;max-width:900px;margin:0 auto}
  h1{font-size:1.5rem}.meta{color:#666;font-size:.85rem;margin-bottom:24px}
  .summary{display:grid;grid-template-columns:repeat(5,1fr);gap:12px;margin-bottom:28px}
  .sc{background:#f4f6fb;border:1px solid #e0e3f0;border-radius:10px;padding:12px;text-align:center}
  .sv{font-size:1.5rem;font-weight:700;font-family:monospace}.sl{font-size:.7rem;color:#888;margin-top:3px}
  table{width:100%;border-collapse:collapse;font-size:.85rem}
  th{background:#f0f2fb;padding:9px 10px;text-align:left;border-bottom:2px solid #dde;font-size:.75rem;text-transform:uppercase}
  td{padding:8px 10px;border-bottom:1px solid #eef}tr:hover td{background:#f8f9fe}</style></head><body>
  <h1>🎯 JEE Main Q-Bank · Progress Report</h1>
  <div class="meta">Generated ${date} · ${rows.length} chapters</div>
  <div class="summary">
    <div class="sc"><div class="sv">${gAns}</div><div class="sl">Attempted</div></div>
    <div class="sc"><div class="sv" style="color:#00a870">${gCor}</div><div class="sl">Correct</div></div>
    <div class="sc"><div class="sv" style="color:#e05270">${gAns-gCor}</div><div class="sl">Wrong</div></div>
    <div class="sc"><div class="sv" style="color:#e6952a">${gAns>0?Math.round(gCor/gAns*100):0}%</div><div class="sl">Accuracy</div></div>
    <div class="sc"><div class="sv">${fmtTime(Math.round(gTime/1000))}</div><div class="sl">Time</div></div>
  </div>
  <table><thead><tr><th>Sub</th><th>Chapter</th><th>Progress</th><th>Accuracy</th><th>Correct</th><th>Wrong</th><th>Time</th></tr></thead>
  <tbody>${trs}</tbody></table>
  <script>window.print();<\/script></body></html>`);
  win.document.close();
}

// ─── WELCOME ──────────────────────────────────────────────────────────────────
function showWelcome() {
  state.searchMode=false; state.showProgress=false;
  stopChapterTimer();
  document.getElementById('global-search').value='';
  document.getElementById('main-panel').innerHTML=`
  <div class="welcome fade-in">
    <div class="welcome-icon">🎯</div>
    <div class="welcome-title">99 Percentile Q-Bank</div>
    <div class="welcome-sub">JEE Main — 3138 questions across Physics, Chemistry & Mathematics.<br>Select a chapter from the sidebar.</div>
    <div class="welcome-cards">
      <div class="wc"><div class="wc-num" style="color:var(--accent-p)">1140</div><div class="wc-lbl">Physics</div></div>
      <div class="wc"><div class="wc-num" style="color:var(--accent-c)">930</div><div class="wc-lbl">Chemistry</div></div>
      <div class="wc"><div class="wc-num" style="color:var(--accent-m)">1068</div><div class="wc-lbl">Mathematics</div></div>
    </div>
    <div class="welcome-tip">Press <kbd style="background:var(--surface);padding:2px 6px;border-radius:4px;font-family:var(--mono)">/</kbd> to search · <kbd style="background:var(--surface);padding:2px 6px;border-radius:4px;font-family:var(--mono)">P</kbd> for progress</div>
  </div>`;
}

// ─── SIDEBAR ──────────────────────────────────────────────────────────────────
function openSidebar()  { document.getElementById('sidebar').classList.add('open'); document.getElementById('sidebar-overlay').classList.add('visible'); }
function closeSidebar() { document.getElementById('sidebar').classList.remove('open'); document.getElementById('sidebar-overlay').classList.remove('visible'); }
function toggleSidebar(){ document.getElementById('sidebar').classList.contains('open') ? closeSidebar() : openSidebar(); }

// ─── HELPERS & BUILT-IN OFFLINE/ONLINE LATEX + DIAGRAM ENGINE ─────────────────
const LATEX_SYMBOLS = {
  '\\alpha': 'α', '\\beta': 'β', '\\gamma': 'γ', '\\delta': 'δ', '\\epsilon': 'ϵ',
  '\\varepsilon': 'ε', '\\zeta': 'ζ', '\\eta': 'η', '\\theta': 'θ', '\\vartheta': 'ϑ',
  '\\iota': 'ι', '\\kappa': 'κ', '\\lambda': 'λ', '\\mu': 'μ', '\\nu': 'ν',
  '\\xi': 'ξ', '\\pi': 'π', '\\rho': 'ρ', '\\sigma': 'σ', '\\tau': 'τ',
  '\\upsilon': 'υ', '\\phi': 'φ', '\\varphi': 'ϕ', '\\chi': 'χ', '\\psi': 'ψ',
  '\\omega': 'ω', '\\Gamma': 'Γ', '\\Delta': 'Δ', '\\Theta': 'Θ', '\\Lambda': 'Λ',
  '\\Xi': 'Ξ', '\\Pi': 'Π', '\\Sigma': 'Σ', '\\Upsilon': 'Υ', '\\Phi': 'Φ',
  '\\Psi': 'Ψ', '\\Omega': 'Ω',
  '\\times': ' × ', '\\cdot': ' · ', '\\div': ' ÷ ', '\\pm': ' ± ', '\\mp': ' ∓ ',
  '\\leq': ' ≤ ', '\\le': ' ≤ ', '\\geq': ' ≥ ', '\\ge': ' ≥ ',
  '\\neq': ' ≠ ', '\\ne': ' ≠ ', '\\approx': ' ≈ ', '\\equiv': ' ≡ ',
  '\\sim': ' ∼ ', '\\simeq': ' ≃ ', '\\propto': ' ∝ ', '\\ll': ' ≪ ', '\\gg': ' ≫ ',
  '\\Rightarrow': ' ⇒ ', '\\Leftarrow': ' ⇐ ', '\\Leftrightarrow': ' ⇔ ',
  '\\rightarrow': ' → ', '\\to': ' → ', '\\leftarrow': ' ← ',
  '\\longrightarrow': ' ⟶ ', '\\longleftarrow': ' ⟵ ',
  '\\rightleftharpoons': ' ⇌ ', '\\uparrow': '↑', '\\downarrow': '↓',
  '\\therefore': ' ∴ ', '\\because': ' ∵ ', '\\forall': '∀', '\\exists': '∃',
  '\\in': ' ∈ ', '\\notin': ' ∉ ', '\\subset': ' ⊂ ', '\\subseteq': ' ⊆ ',
  '\\cup': ' ∪ ', '\\cap': ' ∩ ', '\\emptyset': '∅',
  '\\infty': '∞', '\\partial': '∂', '\\nabla': '∇',
  '\\int': '∫', '\\oint': '∮', '\\sum': '∑', '\\prod': '∏',
  '\\circ': '°', '\\prime': '′', '\\dots': '…', '\\ldots': '…', '\\cdots': '⋯',
  '\\triangle': '△', '\\angle': '∠', '\\perp': '⊥', '\\parallel': '∥',
  '\\ell': 'ℓ', '\\hbar': 'ℏ', '\\AA': 'Å',
  '\\quad': '  ', '\\qquad': '    ', '\\,': ' ', '\\;': ' ', '\\:': ' ', '\\!': '',
  '\\sin': '<span class="m-rm">sin</span> ',
  '\\cos': '<span class="m-rm">cos</span> ',
  '\\tan': '<span class="m-rm">tan</span> ',
  '\\cot': '<span class="m-rm">cot</span> ',
  '\\sec': '<span class="m-rm">sec</span> ',
  '\\csc': '<span class="m-rm">csc</span> ',
  '\\cosec': '<span class="m-rm">cosec</span> ',
  '\\log': '<span class="m-rm">log</span> ',
  '\\ln': '<span class="m-rm">ln</span> ',
  '\\lim': '<span class="m-rm">lim</span> ',
  '\\max': '<span class="m-rm">max</span>',
  '\\min': '<span class="m-rm">min</span>',
  '\\det': '<span class="m-rm">det</span> '
};

function extractBracedArg(str, startIdx) {
  let i = startIdx;
  while (i < str.length && /\s/.test(str[i])) i++;
  if (str[i] !== '{') return null;
  let depth = 0;
  let contentStart = i + 1;
  for (; i < str.length; i++) {
    if (str[i] === '\\') { i++; continue; }
    if (str[i] === '{') depth++;
    else if (str[i] === '}') {
      depth--;
      if (depth === 0) {
        return { content: str.slice(contentStart, i), endIdx: i + 1 };
      }
    }
  }
  return { content: str.slice(contentStart), endIdx: str.length };
}

function replaceLatexCommand1Arg(s, cmd, replacer) {
  let out = '';
  let idx = 0;
  while (idx < s.length) {
    const pos = s.indexOf(cmd, idx);
    if (pos === -1) { out += s.slice(idx); break; }
    // Ensure full command match
    const afterCmd = pos + cmd.length;
    if (/[a-zA-Z]/.test(s[afterCmd] || '')) {
      out += s.slice(idx, afterCmd);
      idx = afterCmd;
      continue;
    }
    out += s.slice(idx, pos);
    let scan = afterCmd;
    // Optional bracket argument e.g. \sqrt[3]{x}
    let optArg = null;
    while (scan < s.length && /\s/.test(s[scan])) scan++;
    if (s[scan] === '[') {
      const closeBr = s.indexOf(']', scan);
      if (closeBr !== -1) {
        optArg = s.slice(scan + 1, closeBr);
        scan = closeBr + 1;
      }
    }
    const arg1 = extractBracedArg(s, scan);
    if (arg1) {
      out += replacer(formatInnerMath(arg1.content), optArg ? formatInnerMath(optArg) : null);
      idx = arg1.endIdx;
    } else {
      out += cmd;
      idx = afterCmd;
    }
  }
  return out;
}

function replaceLatexCommand2Args(s, cmd, replacer) {
  let out = '';
  let idx = 0;
  while (idx < s.length) {
    const pos = s.indexOf(cmd, idx);
    if (pos === -1) { out += s.slice(idx); break; }
    const afterCmd = pos + cmd.length;
    if (/[a-zA-Z]/.test(s[afterCmd] || '')) {
      out += s.slice(idx, afterCmd);
      idx = afterCmd;
      continue;
    }
    out += s.slice(idx, pos);
    const arg1 = extractBracedArg(s, afterCmd);
    if (arg1) {
      const arg2 = extractBracedArg(s, arg1.endIdx);
      if (arg2) {
        out += replacer(formatInnerMath(arg1.content), formatInnerMath(arg2.content));
        idx = arg2.endIdx;
        continue;
      }
    }
    out += cmd;
    idx = afterCmd;
  }
  return out;
}

function formatInnerMath(tex) {
  if (!tex) return '';
  let s = tex;

  // Handle environments: aligned, gathered, array, cases
  s = s.replace(/\\begin\{(aligned|gathered|cases)\}([\s\S]*?)\\end\{\1\}/g, (_, env, body) => {
    const lines = body.split(/\\\\/).map(line => line.replace(/&/g, ' ').trim()).filter(Boolean);
    return `<span class="m-aligned">${lines.map(l => formatInnerMath(l)).join('<br>')}</span>`;
  });
  s = s.replace(/\\begin\{array\}(?:\{[^}]*\})?([\s\S]*?)\\end\{array\}/g, (_, body) => {
    const clean = body.replace(/\\hline/g, '');
    const lines = clean.split(/\\\\/).map(line => line.replace(/&/g, ' &nbsp; ').trim()).filter(Boolean);
    return `<span class="m-aligned">${lines.map(l => formatInnerMath(l)).join('<br>')}</span>`;
  });

  // Remove \left and \right sizing prefixes
  s = s.replace(/\\left\s*(\.|[()[\]|\\{}])/g, (_, d) => d === '.' ? '' : d);
  s = s.replace(/\\right\s*(\.|[()[\]|\\{}])/g, (_, d) => d === '.' ? '' : d);
  s = s.replace(/\\left/g, '').replace(/\\right/g, '');

  // 2-argument commands: \frac, \dfrac, \tfrac, \stackrel, \underset, \overset
  for (let pass = 0; pass < 3; pass++) {
    s = replaceLatexCommand2Args(s, '\\frac', (n, d) => `<span class="m-frac"><span class="m-num">${n}</span><span class="m-den">${d}</span></span>`);
    s = replaceLatexCommand2Args(s, '\\dfrac', (n, d) => `<span class="m-frac"><span class="m-num">${n}</span><span class="m-den">${d}</span></span>`);
    s = replaceLatexCommand2Args(s, '\\tfrac', (n, d) => `<span class="m-frac"><span class="m-num">${n}</span><span class="m-den">${d}</span></span>`);
    s = replaceLatexCommand2Args(s, '\\stackrel', (t, b) => `${b}<sup>${t}</sup>`);
    s = replaceLatexCommand2Args(s, '\\overset', (t, b) => `${b}<sup>${t}</sup>`);
    s = replaceLatexCommand2Args(s, '\\underset', (b, m) => `${m}<sub>${b}</sub>`);
  }

  // 1-argument commands: \sqrt, \mathrm, \text, \mathbf, \overrightarrow, \vec, \hat, \bar, \overline
  for (let pass = 0; pass < 3; pass++) {
    s = replaceLatexCommand1Arg(s, '\\sqrt', (rad, root) =>
      `${root ? `<sup>${root}</sup>` : ''}<span class="m-sqrt"><span class="m-sqrt-sym">√</span><span class="m-rad">${rad}</span></span>`
    );
    s = replaceLatexCommand1Arg(s, '\\mathrm', c => `<span class="m-rm">${c}</span>`);
    s = replaceLatexCommand1Arg(s, '\\text', c => `<span class="m-rm">${c}</span>`);
    s = replaceLatexCommand1Arg(s, '\\textbf', c => `<strong class="m-rm">${c}</strong>`);
    s = replaceLatexCommand1Arg(s, '\\mathbf', c => `<strong class="m-rm">${c}</strong>`);
    s = replaceLatexCommand1Arg(s, '\\mathcal', c => `<span>${c}</span>`);
    s = replaceLatexCommand1Arg(s, '\\operatorname', c => `<span class="m-rm">${c}</span>`);
    s = replaceLatexCommand1Arg(s, '\\overrightarrow', c => `<span class="m-vec">${c}⃗</span>`);
    s = replaceLatexCommand1Arg(s, '\\vec', c => `${c}⃗`);
    s = replaceLatexCommand1Arg(s, '\\hat', c => `${c}̂`);
    s = replaceLatexCommand1Arg(s, '\\bar', c => `<span class="m-vec">${c}</span>`);
    s = replaceLatexCommand1Arg(s, '\\overline', c => `<span class="m-vec">${c}</span>`);
    s = replaceLatexCommand1Arg(s, '\\underline', c => `<u>${c}</u>`);
  }

  // Braced superscripts and subscripts: ^{...} and _{...}
  for (let pass = 0; pass < 2; pass++) {
    s = replaceLatexCommand1Arg(s, '^', c => `<sup>${c}</sup>`);
    s = replaceLatexCommand1Arg(s, '_', c => `<sub>${c}</sub>`);
  }
  // Single-token superscripts and subscripts: ^2, _0, ^\prime
  s = s.replace(/\^(\\prime|\\circ|[a-zA-Z0-9+-])/g, (_, tok) => `<sup>${LATEX_SYMBOLS[tok] || tok}</sup>`);
  s = s.replace(/_([a-zA-Z0-9+-])/g, '<sub>$1</sub>');

  // Escaped braces
  s = s.replace(/\\\{/g, '{').replace(/\\\}/g, '}').replace(/\\_/g, '_');

  // Replace known symbols (longest first so \longrightarrow matches before \to, \varepsilon before \epsilon)
  const sortedKeys = Object.keys(LATEX_SYMBOLS).sort((a, b) => b.length - a.length);
  for (const k of sortedKeys) {
    if (s.includes(k)) {
      s = s.split(k).join(LATEX_SYMBOLS[k]);
    }
  }

  // Line breaks and non-breaking spaces inside math
  s = s.replace(/\\\\/g, '<br>');
  s = s.replace(/~/g, '&nbsp;');
  // Clean remaining stray braces
  s = s.replace(/[{}]/g, '');
  return s;
}

const MAX_IMG_AUTO_RETRIES = 3;
let __diagramBridgeSeq = 0;
const __pendingDiagramRequests = new Map();

function escapeHtml(str) {
  return escapeHtmlAttr(str == null ? '' : String(str));
}

function sanitizeImgAttrs(attrText) {
  if (!attrText) return '';
  return attrText
    .replace(/\bcrossorigin(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?/gi, '')
    .replace(/\breferrerpolicy(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?/gi, '')
    .replace(/\bloading(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?/gi, '')
    .replace(/\bonerror(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?/gi, '')
    .replace(/\bonload(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?/gi, '')
    .replace(/\bdata-orig-src(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?/gi, '')
    .trim();
}

function buildProtectedImgTag(pre, src, post) {
  const cleanSrc = escapeHtmlAttr(String(src || '').trim());
  const cleanPre = sanitizeImgAttrs(pre);
  const cleanPost = sanitizeImgAttrs(post);
  const extraAttrs = [cleanPre, cleanPost].filter(Boolean).join(' ');
  return `<img${extraAttrs ? ' ' + extraAttrs : ''} src="${cleanSrc}" data-orig-src="${cleanSrc}" referrerpolicy="no-referrer" loading="lazy" decoding="async" onload="handleImgLoad(this)" onerror="handleImgError(this)">`;
}

function prepareQuestionHtml(raw) {
  if (!raw) return '';
  let html = String(raw);

  // 1. Extract and protect every <img> tag BEFORE any math/LaTeX transforms so
  // underscores in CDN URLs (e.g. ts_eamcet, 99_percentile_module) are never
  // corrupted into <sub>...</sub> by formatInnerMath().
  const protectedImgs = [];
  html = html.replace(/<img\s+([^>]*?)src=(["'])([^"']+)\2([^>]*)>/gi, (_, pre, _q, src, post) => {
    const idx = protectedImgs.length;
    protectedImgs.push(buildProtectedImgTag(pre, src, post));
    return `@@IMGTOKEN${idx}@@`;
  });

  // 2. Convert display math $$...$$ and \[...\]
  html = html.replace(/\$\$([\s\S]*?)\$\$/g, (_, m) => `<span class="m-math m-block">${formatInnerMath(m)}</span>`);
  html = html.replace(/\\\[([\s\S]*?)\\\]/g, (_, m) => `<span class="m-math m-block">${formatInnerMath(m)}</span>`);

  // 3. Convert inline math \(...\) and $...$
  html = html.replace(/\\\(([\s\S]*?)\\\)/g, (_, m) => `<span class="m-math">${formatInnerMath(m)}</span>`);
  html = html.replace(/\$([^$]+?)\$/g, (_, m) => `<span class="m-math">${formatInnerMath(m)}</span>`);

  // 4. If raw standalone LaTeX commands remain outside delimiters, format them too
  if (/\\(frac|sqrt|mathrm|begin|Rightarrow|times|alpha|beta|theta|pi|Omega)/.test(html)) {
    html = formatInnerMath(html);
  }

  // Convert literal \r\n or \n into <br> where appropriate
  html = html.replace(/\r?\n/g, '<br>');

  // 5. Restore protected <img> tags intact
  if (protectedImgs.length > 0) {
    html = html.replace(/@@IMGTOKEN(\d+)@@/g, (_, idx) => protectedImgs[Number(idx)] || '');
  }
  return html;
}

function stripLatexPreview(raw) {
  if (!raw) return '';
  return prepareQuestionHtml(raw)
    .replace(/<[^>]*>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function isEffectiveOnline() {
  try {
    if (window.FocusEliteBridge && typeof window.FocusEliteBridge.isDeviceOnline === 'function') {
      return Boolean(window.FocusEliteBridge.isDeviceOnline());
    }
  } catch (_) {}
  return typeof navigator === 'undefined' ? true : navigator.onLine !== false;
}

function getDiagramDiagnosticMessage(rawSrc) {
  try {
    if (window.FocusEliteBridge && typeof window.FocusEliteBridge.getDiagramDiagnostic === 'function') {
      const msg = window.FocusEliteBridge.getDiagramDiagnostic(rawSrc || '');
      if (msg && String(msg).trim()) return String(msg).trim();
    }
  } catch (_) {}
  return isEffectiveOnline()
    ? 'Question diagram could not be loaded — check connection and tap Retry'
    : 'Offline — question diagram will load once connected';
}

function handleImgLoad(imgEl) {
  if (!imgEl) return;
  imgEl.dataset.retryCount = '0';
  imgEl.classList.remove('img-loading');
}

function showImgFallbackCard(imgEl, rawSrc, attempts, overrideDiagMsg) {
  if (!imgEl || imgEl.dataset.fallbackApplied === '1') return;
  imgEl.dataset.fallbackApplied = '1';
  const safeSrc = escapeHtmlAttr(rawSrc || '');
  const diagMsg = (overrideDiagMsg && String(overrideDiagMsg).trim())
    ? String(overrideDiagMsg).trim()
    : getDiagramDiagnosticMessage(rawSrc);

  try {
    if (window.FocusEliteBridge && typeof window.FocusEliteBridge.reportImageError === 'function') {
      const jsOnline = typeof navigator === 'undefined' ? true : navigator.onLine !== false;
      window.FocusEliteBridge.reportImageError(rawSrc || '', attempts, jsOnline);
    }
  } catch (_) {}

  const wrapper = document.createElement('div');
  wrapper.className = 'img-offline-fallback';
  wrapper.dataset.origSrc = rawSrc || '';
  wrapper.dataset.retryCount = String(attempts);
  const retryHint = attempts > 0 ? ` (attempt ${attempts})` : '';
  wrapper.innerHTML = `
    <div class="img-fallback-text">
      <span class="img-fallback-title">Question diagram unavailable${escapeHtml(retryHint)}</span>
      <span class="img-fallback-detail">${escapeHtml(diagMsg)}</span>
    </div>
    <button class="btn btn-xs btn-primary" type="button" data-retry-src="${safeSrc}" onclick="retryLoadImg(this, false)">↻ Retry</button>`;
  imgEl.replaceWith(wrapper);
}

window.__onDiagramDataUri = function(reqId, dataUri, diagMsg) {
  const entry = __pendingDiagramRequests.get(reqId);
  if (!entry) return;
  __pendingDiagramRequests.delete(reqId);
  const { imgEl, rawSrc, attempts } = entry;
  if (!imgEl || !imgEl.isConnected) return;
  if (dataUri && typeof dataUri === 'string' && dataUri.startsWith('data:image/')) {
    imgEl.dataset.bridgeFallbackTried = '1';
    imgEl.dataset.fallbackApplied = '0';
    imgEl.onload = function() { handleImgLoad(this); };
    imgEl.onerror = function() {
      showImgFallbackCard(this, rawSrc, attempts, 'Diagram image could not be decoded');
    };
    imgEl.src = dataUri;
  } else {
    showImgFallbackCard(imgEl, rawSrc, attempts, diagMsg);
  }
};

function handleImgError(imgEl) {
  if (!imgEl || imgEl.dataset.fallbackApplied === '1') return;
  const rawSrc = imgEl.getAttribute('data-orig-src') || imgEl.getAttribute('src') || '';
  const attempts = Number(imgEl.dataset.retryCount || '0') || 0;

  // Automatic 1-time native HTTPS -> base64 data URI fallback so file:// WebView origin
  // or intercepted response quirks never leave a broken image icon when bytes are reachable.
  if (rawSrc &&
      rawSrc.startsWith('https://') &&
      imgEl.dataset.bridgeFallbackTried !== '1' &&
      window.FocusEliteBridge &&
      typeof window.FocusEliteBridge.requestDiagramDataUri === 'function') {
    imgEl.dataset.bridgeFallbackTried = '1';
    const reqId = 'diag_' + (++__diagramBridgeSeq);
    __pendingDiagramRequests.set(reqId, { imgEl, rawSrc, attempts });
    const fetchUrl = attempts > 0
      ? rawSrc + (rawSrc.includes('?') ? '&' : '?') + 'retry=' + attempts + '&t=' + Date.now()
      : rawSrc;
    try {
      window.FocusEliteBridge.requestDiagramDataUri(fetchUrl, reqId);
      return;
    } catch (_) {
      __pendingDiagramRequests.delete(reqId);
    }
  }

  showImgFallbackCard(imgEl, rawSrc, attempts, null);
}

function retryLoadImg(btnEl, isAutoRetry) {
  const wrapper = btnEl && btnEl.closest ? btnEl.closest('.img-offline-fallback') : null;
  if (!wrapper || wrapper.dataset.retrying === '1') return;

  const src = wrapper.dataset.origSrc || (btnEl ? btnEl.getAttribute('data-retry-src') : '') || '';
  if (!src) return;

  const prevAttempts = Number(wrapper.dataset.retryCount || '0') || 0;
  if (isAutoRetry && prevAttempts >= MAX_IMG_AUTO_RETRIES) {
    return;
  }

  wrapper.dataset.retrying = '1';
  if (btnEl) {
    btnEl.disabled = true;
    btnEl.textContent = 'Loading…';
  }

  const nextAttempt = prevAttempts + 1;
  const img = document.createElement('img');
  // Set metadata and handlers BEFORE assigning src so cached/fast failures never race.
  img.className = 'img-loading';
  img.setAttribute('data-orig-src', src);
  img.dataset.retryCount = String(nextAttempt);
  img.setAttribute('referrerpolicy', 'no-referrer');
  img.setAttribute('decoding', 'async');
  img.onload = function() {
    handleImgLoad(this);
  };
  img.onerror = function() {
    handleImgError(this);
  };
  const sep = src.includes('?') ? '&' : '?';
  img.src = src + sep + 'retry=' + nextAttempt + '&t=' + Date.now();
  wrapper.replaceWith(img);
}

function retryOfflineDiagrams(isAutoRetry) {
  const auto = isAutoRetry !== false;
  document.querySelectorAll('.img-offline-fallback button').forEach(btn => retryLoadImg(btn, auto));
}

window.onNativeNetworkRestored = function() {
  retryOfflineDiagrams(true);
};

function exitPracticeSession() {
  if (window.FocusEliteBridge && typeof window.FocusEliteBridge.exitPractice === 'function') {
    window.FocusEliteBridge.exitPractice();
  } else {
    window.history.back();
  }
}

window.onMathJaxLoaded = function() {
  const main = document.getElementById('main-panel');
  if (main) typesetMath(main);
};

function typesetMath(el) {
  if (!el) return;
  if (window.MathJax && typeof window.MathJax.typesetPromise === 'function') {
    MathJax.typesetPromise([el]).catch(() => {});
  }
}

function fmtTime(s) {
  if (!s || s<=0) return '—';
  if (s<60)    return `${s}s`;
  if (s<3600)  return `${Math.floor(s/60)}m ${s%60}s`;
  return `${Math.floor(s/3600)}h ${Math.floor((s%3600)/60)}m`;
}

function shuffle(arr) {
  const a=[...arr];
  for(let i=a.length-1;i>0;i--){const j=Math.floor(Math.random()*(i+1));[a[i],a[j]]=[a[j],a[i]];}
  return a;
}

function onKeyDown(e) {
  if (['INPUT','TEXTAREA'].includes(document.activeElement.tagName)) return;
  if (e.key==='/')  { e.preventDefault(); toggleMobileSearch(true); document.getElementById('global-search').focus(); }
  if (e.key==='p'||e.key==='P') renderProgressPage();
  if (e.key==='Escape') { toggleMobileSearch(false); document.getElementById('global-search').blur(); closeMockModal(); document.getElementById('backups-modal')?.classList.remove('open'); }
}

function onResize() {
  if (window.innerWidth > 768) closeSidebar();
  if (window.innerWidth > 640) toggleMobileSearch(false);
}

let toastTimer;
function toast(msg) {
  const el=document.getElementById('toast');
  el.textContent=msg; el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer=setTimeout(()=>el.classList.remove('show'),2400);
}

// ─── SW + INSTALL ──────────────────────────────────────────────────────────────
function registerSW() {
  if ('serviceWorker' in navigator)
    navigator.serviceWorker.register('./sw.js').catch(()=>{});
}
let deferredInstall=null;
function setupInstallPrompt() {
  window.addEventListener('beforeinstallprompt', e => {
    e.preventDefault(); deferredInstall=e;
    document.getElementById('install-banner')?.classList.add('visible');
  });
  window.addEventListener('appinstalled', () => {
    document.getElementById('install-banner')?.classList.remove('visible');
    toast('✓ App installed!');
  });
}
function installApp() {
  if (!deferredInstall) return;
  deferredInstall.prompt();
  deferredInstall.userChoice.then(r => { if(r.outcome==='accepted') toast('Installing…'); deferredInstall=null; });
}
function dismissInstall() { document.getElementById('install-banner')?.classList.remove('visible'); }

// ─── SWIPE ────────────────────────────────────────────────────────────────────
function setupSwipeGesture() {
  let sx=0,sy=0;
  document.addEventListener('touchstart',e=>{sx=e.touches[0].clientX;sy=e.touches[0].clientY;},{passive:true});
  document.addEventListener('touchend',e=>{
    const dx=e.changedTouches[0].clientX-sx, dy=e.changedTouches[0].clientY-sy;
    if(Math.abs(dx)<Math.abs(dy)*1.5||Math.abs(dx)<60) return;
    if(sx<40&&dx>60) openSidebar();
    else if(dx<-60&&document.getElementById('sidebar').classList.contains('open')) closeSidebar();
  },{passive:true});
}

// ─── START ────────────────────────────────────────────────────────────────────
boot();
