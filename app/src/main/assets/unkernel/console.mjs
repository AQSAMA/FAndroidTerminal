// SPDX-License-Identifier: GPL-3.0-only
import { createKernel, checkSupport, openDataDisk, bundledBoot, fetchRoutes } from './web.mjs';
import { Terminal } from './xterm.mjs';
import { FitAddon } from './addon-fit.mjs';

const byId = id => document.getElementById(id);
const params = new URLSearchParams(location.search);
const ar = params.get('lang') === 'ar';
const mirror = params.get('packages') === 'on';
const t = (en, arabic) => ar ? arabic : en;
if (ar) {
  document.documentElement.dir = 'rtl';
  document.documentElement.lang = 'ar';
  for (const [id, text] of Object.entries({
    packages: 'الحزم', title: 'حزم ألباين', label: 'اسم الحزمة',
    done: 'تم', saved: 'حُفظت التغييرات على القرص', 'retry-save': 'إعادة محاولة الحفظ', another: 'تثبيت حزمة أخرى',
    install: 'تثبيت', update: 'تحديث الفهرس', upgrade: 'مراجعة الترقية',
    'maintenance-title': 'الحزم المثبّتة', 'maintenance-copy': 'حدّث الأدوات المثبّتة على هذا الجهاز الافتراضي.',
    'upgrade-title': 'هل تريد ترقية جميع الحزم؟',
    'upgrade-copy': 'قد تتغيّر حزم ألباين في هذا الجهاز الافتراضي. لا تتغيّر تطبيقات أندرويد أو البيئات الأخرى. إذا توقفت العملية، فقد تبقى التغييرات التي طُبّقت.',
    'upgrade-cancel': 'إلغاء', 'upgrade-confirm': 'ترقية الكل',
    'details-label': 'مخرجات الأمر', enter: 'إدخال'
  })) byId(id).textContent = text;
  for (const [id, text] of Object.entries({
    'keys-primary': 'مفاتيح الطرفية', 'keys-extra': 'مفاتيح الطرفية الإضافية',
    left: 'يسار', right: 'يمين', up: 'فوق', down: 'أسفل',
    slash: 'شرطة مائلة', dash: 'شرطة', home: 'بداية السطر', end: 'نهاية السطر',
    'page-up': 'الصفحة السابقة', 'page-down': 'الصفحة التالية', close: 'إغلاق'
  })) byId(id).setAttribute('aria-label', text);
}
const status = text => { byId('status').textContent = text; };
byId('network').textContent = mirror
  ? t('Package downloads allowed', 'تنزيل الحزم مسموح')
  : t('Network off', 'بلا شبكة');
const failure = text => { byId('message').hidden = false; byId('message').textContent = text; };
const phase = name => { document.title = name; document.body.dataset.phase = name; };
const manager = byId('manager');
const upgradeDialog = byId('upgrade-dialog');
const panel = byId('package-result');
const details = byId('details');
const saveWarning = byId('save-status');
const retrySave = byId('retry-save');
let pendingSummary;
const report = (summary, {log = '', tone = ''} = {}) => {
  byId('result-summary').hidden = false;
  byId('saved').hidden = true;
  panel.hidden = false;
  panel.dataset.tone = tone;
  byId('response').textContent = summary;
  details.open = false;
  details.hidden = !log;
  byId('command-output').textContent = log;
};
const keys = {
  esc: '\x1b', tab: '\t', left: '\x1b[D', up: '\x1b[A', down: '\x1b[B', right: '\x1b[C',
  enter: '\r', slash: '/', dash: '-', home: '\x1b[H', end: '\x1b[F', 'page-up': '\x1b[5~', 'page-down': '\x1b[6~'
};
const term = new Terminal({
  theme: {background: '#1b1b1a', foreground: '#f5f1e7', cursor: '#ffac7a', green: '#82dabb',
          blue: '#99c9ff', brightBlue: '#b1d5ff', selectionBackground: '#684429'},
  fontSize: 14, lineHeight: 1.15, fontFamily: 'monospace', scrollback: 3000, cursorBlink: true,
  allowProposedApi: false, allowTransparency: false, windowOptions: {}, screenReaderMode: params.get('reader') === 'on'
});
term.parser.registerOscHandler(52, () => true); // No guest clipboard writes or reads.
const fit = new FitAddon();
term.loadAddon(fit);
term.open(byId('surface'));
fit.fit();
new ResizeObserver(() => fit.fit()).observe(byId('surface'));
let vm, disk, ctrl = false, busy = false, stopping = false, failedWrite = false;
let exitDone, endTask;
let active = false, started = false, stopAttempt = 0, syncAttempt = 0;
term.onResize(({cols, rows}) => vm?.resize(cols, rows));
const setCtrl = enabled => { ctrl = enabled; byId('ctrl').setAttribute('aria-pressed', String(enabled)); };
const input = data => {
  if (!active || !vm || stopping) return;
  if (ctrl) {
    if (/^[a-zA-Z@\[\\\]\^_]$/.test(data)) data = String.fromCharCode(data.charCodeAt(0) & 31);
    setCtrl(false);
  }
  vm.write(data);
};
term.onData(input);
// Pointer actions on the dock must not dismiss the IME if xterm already owns
// input. Leave keyboard/assistive focus on the disclosure when it owns focus.
const preserveInputFocus = event => {
  if (event.button === 0 && document.activeElement === term.textarea) event.preventDefault();
};
function terminalButton(id, press) {
  const button = byId(id);
  button.addEventListener('pointerdown', preserveInputFocus);
  button.addEventListener('click', () => {
    if (!active || !vm || stopping || button.parentElement.hidden) return;
    press();
    term.focus();
  });
}
terminalButton('ctrl', () => setCtrl(!ctrl));
for (const [id, data] of Object.entries(keys)) terminalButton(id, () => input(data));

const disclosure = byId('extra-keys');
const extras = byId('keys-extra');
function disclose(expanded) {
  extras.hidden = !expanded;
  disclosure.closest('footer').dataset.extraKeys = String(expanded);
  disclosure.setAttribute('aria-expanded', String(expanded));
  disclosure.setAttribute('aria-label', expanded
    ? t('Hide extra keys', 'إخفاء المفاتيح الإضافية')
    : t('Show extra keys', 'إظهار المفاتيح الإضافية'));
}
disclose(false);
// This UI-only button is intentionally outside the terminal key dispatch table.
disclosure.addEventListener('pointerdown', preserveInputFocus);
disclosure.addEventListener('click', () => disclose(extras.hidden));
// Bound both the SDK call and the wait for it. A stalled store must not
// leave the terminal paused forever or make a save retry a no-op.
async function within(promise, timeout) {
  let timer;
  try {
    return await Promise.race([
      promise.catch(() => false),
      new Promise(resolve => { timer = setTimeout(() => resolve(false), timeout); })
    ]);
  } finally { clearTimeout(timer); }
}
const runningLabel = t('Alpine VM', 'ألباين الافتراضي');
const savingLabel = t('Saving changes…', 'جارٍ حفظ التغييرات…');
const unsavedLabel = t('Save not confirmed', 'لم يتأكد الحفظ');
function showSaveState(state) {
  const pending = state === 'pending';
  const saved = state === 'saved';
  if (saved) delete manager.dataset.save;
  else manager.dataset.save = state;
  saveWarning.hidden = saved;
  retrySave.disabled = pending || busy || stopping || !active;
  retrySave.hidden = pending;
  byId('save-note').textContent = pending ? savingLabel : failedWrite
    ? t('Disk save failed. Keep Linux open and free up space.', 'تعذّر الحفظ على القرص. أبقِ لينكس مفتوحًا ووفّر مساحة.')
    : t('Disk save not confirmed. Keep Linux open.', 'لم يتأكد الحفظ على القرص. أبقِ لينكس مفتوحًا.');
  // A later disk error must not sit beside an earlier success banner.
  // Keep its transcript available without mislabeling an already saved package.
  byId('result-summary').hidden = !saved && !byId('saved').hidden;
  if (saved && pendingSummary) {
    byId('response').textContent = pendingSummary;
    byId('saved').hidden = false;
    pendingSummary = undefined;
  }
  if (active && !stopping) status(saved ? runningLabel : pending ? savingLabel : unsavedLabel);
}
// A background save can overlap a package command. Only a sync that began
// after apk returned can confirm that action; late callbacks cannot clear a
// newer failure or an in-progress retry.
const sync = async (packageChange = false) => {
  const guest = vm;
  if (!guest) return false;
  const attempt = ++syncAttempt;
  if (packageChange || !saveWarning.hidden) showSaveState('pending');
  const result = await within(Promise.resolve().then(() => guest.sync({timeout: 7000})), 8500);
  if (attempt !== syncAttempt || guest !== vm) return false;
  if (result === true && failedWrite) {
    failedWrite = false;
    byId('message').hidden = true;
  }
  showSaveState(result === true ? 'saved' : 'failed');
  return result === true;
};
retrySave.onclick = async () => {
  if (!active || busy || stopping || manager.dataset.save !== 'failed') return;
  const saved = await sync();
  if (!manager.open || !active || stopping) return;
  if (!saved) retrySave.focus();
  else if (!byId('after-add').hidden) byId('done').focus();
  else byId('close').focus();
};
window.syncDisk = () => stopping ? false : sync();
document.addEventListener('visibilitychange', () => {
  if (document.hidden && active) void window.syncDisk();
});
window.requestSyncAndStop = async () => {
  if (busy) { phase('busy'); return; }
  const guest = vm;
  // Before a kernel exists, no user input or package actions have been accepted.
  if (!guest && !started) { phase('off'); return; }
  const attempt = ++stopAttempt; // Ignore any late result from a superseded save.
  stopping = true;
  phase('sync');
  status(savingLabel);
  const saved = endTask || await sync();
  if (attempt !== stopAttempt) return;
  if (saved) {
    endTask ||= Promise.resolve().then(async () => {
      await guest.stop();
      await exitDone;
      return true;
    }).catch(() => { endTask = undefined; return false; });
    const stopped = await within(endTask, 8000);
    if (attempt !== stopAttempt) return;
    if (stopped) { phase('off'); return; }
  }
  stopping = false;
  phase('unsaved');
  status(unsavedLabel);
  retrySave.disabled = !active;
};
const packButtons = ['install', 'update', 'upgrade', 'upgrade-confirm'];
byId('about').textContent = mirror
  ? t('Install and update Linux tools from the Alpine repository. Your Android apps won’t change.',
      'ثبّت أدوات لينكس وحدّثها من مستودع ألباين. لن تتغيّر تطبيقات أندرويد.')
  : t('This VM is offline. To get packages, review a restart with access to the Alpine mirror for one session.',
      'هذا الجهاز الافتراضي بلا شبكة. لتنزيل الحزم، راجع خيار إعادة التشغيل مع الوصول إلى مستودع ألباين لجلسة واحدة.');
if (!mirror) {
  for (const id of ['add', 'index-actions', 'maintenance']) byId(id).hidden = true;
  const review = byId('review-downloads');
  review.hidden = false;
  review.textContent = t('Review restart for packages', 'مراجعة إعادة التشغيل لتنزيل الحزم');
  // Only the Android dialog can authorize a new boot. This origin remains offline.
  review.onclick = event => {
    if (event.isTrusted && manager.open && active && !stopping && !busy && saveWarning.hidden)
      document.title = 'downloads';
  };
  window.acknowledgePackageReview = () => {
    if (document.title === 'downloads') document.title = document.body.dataset.phase;
  };
}
const newPackageForm = () => {
  byId('after-add').hidden = true;
  byId('add').hidden = !mirror;
  byId('index-actions').hidden = !mirror;
};
byId('another').onclick = () => {
  newPackageForm();
  panel.hidden = true;
  byId('name').focus();
};
byId('done').onclick = () => manager.close();
byId('packages').onclick = () => {
  manager.showModal();
  if (!saveWarning.hidden) retrySave.focus();
};
byId('close').onclick = () => manager.close();
window.closeManager = () => {
  if (upgradeDialog.open) { upgradeDialog.close(); return true; }
  if (!manager.open) return false;
  manager.close();
  return true;
};
manager.onclose = () => {
  if (upgradeDialog.open) upgradeDialog.close();
  term.focus();
};
upgradeDialog.onclose = () => { if (manager.open) byId('upgrade').focus(); };
byId('upgrade-cancel').onclick = () => upgradeDialog.close();
// apk release variants can change their output. Never guess a version/count;
// the command's exit status is the source of truth for success or failure.
function summaryFor([operation, name], transcript) {
  const ltr = text => '\u2066' + text + '\u2069';
  if (operation === 'add') {
    const versions = transcript.matchAll(/^\(\d+\/\d+\) (?:Installing|Upgrading) ([a-zA-Z0-9._+-]+) \((?:[a-zA-Z0-9._+~-]+ -> )?([a-zA-Z0-9._+~-]+)\)$/gm);
    for (const [, pkg, version] of versions) {
      if (pkg === name) return t('Installed ' + pkg + ' ' + version, 'تم تثبيت ' + ltr(pkg + ' ' + version));
    }
    return t('Package ready: ' + name, 'الحزمة جاهزة: ' + ltr(name));
  }
  if (operation === 'update') return t('Package index refreshed', 'تم تحديث فهرس الحزم');
  const upgrades = new Set(Array.from(transcript.matchAll(/^\(\d+\/\d+\) Upgrading ([a-zA-Z0-9._+-]+) \([a-zA-Z0-9._+~-]+ -> [a-zA-Z0-9._+~-]+\)$/gm), m => m[1])).size;
  if (!upgrades) return t('Package upgrade complete', 'اكتملت ترقية الحزم');
  const count = new Intl.NumberFormat(ar ? 'ar-IQ' : 'en').format(upgrades);
  return t('Upgraded ' + count + (upgrades === 1 ? ' package' : ' packages'), 'الحزم التي تمت ترقيتها: ' + count);
}

function sessionSummary([operation, name]) {
  if (operation === 'add') return t(name + ' · This session only', '\u2066' + name + '\u2069 · لهذه الجلسة فقط');
  if (operation === 'update') return t('Package index · This session only', 'فهرس الحزم · لهذه الجلسة فقط');
  return t('Package upgrades · This session only', 'ترقيات الحزم · لهذه الجلسة فقط');
}

async function apk(args) {
  if (!active || !vm || !mirror || busy || stopping || !saveWarning.hidden) return;
  busy = true;
  newPackageForm();
  byId('name').disabled = true;
  packButtons.forEach(id => { byId(id).disabled = true; });
  const action = ({
    add: t('Installing package…', 'جارٍ تثبيت الحزمة…'),
    update: t('Refreshing package index…', 'جارٍ تحديث فهرس الحزم…'),
    upgrade: t('Upgrading packages…', 'جارٍ ترقية الحزم…')
  })[args[0]];
  report(action);
  const command = '$ apk ' + args.join(' ');
  try {
    const result = await vm.exec('/sbin/apk', ['--no-progress', ...args], {
      user: 'root', timeout: 180000, maxBuffer: 1 << 20, env: {LC_ALL: 'C'}
    });
    const ok = result.exitCode === 0;
    const transcript = [result.stdout, result.stderr].filter(Boolean).join('\n');
    // A zero exit code says what changed in the running guest, not what
    // made it onto disk. Retry only the flush, never the package command.
    if (ok) pendingSummary = summaryFor(args, transcript);
    report(ok ? sessionSummary(args) : t('Package action failed', 'تعذرت العملية على الحزم'), {
      log: [command, transcript.slice(-8000).trim()].filter(Boolean).join('\n'),
      tone: ok ? '' : 'error'
    });
    if (ok && args[0] === 'add') {
      byId('name').value = '';
      byId('add').hidden = true;
      byId('index-actions').hidden = true;
      byId('after-add').hidden = false;
    }
    await sync(true);
  } catch (e) {
    report(t('Package action interrupted', 'انقطعت العملية على الحزم'), {
      log: [command, String(e?.message ?? '').slice(-1200)].join('\n'),
      tone: 'error'
    });
  } finally {
    busy = false;
    byId('name').disabled = false;
    packButtons.forEach(id => { byId(id).disabled = false; });
    retrySave.disabled = !active || manager.dataset.save === 'pending';
    if (vm) phase('active');
    if (manager.open && active) {
      if (!saveWarning.hidden) retrySave.focus();
      else if (!byId('after-add').hidden) byId('done').focus();
    }
  }
}
byId('add').onsubmit = e => {
  e.preventDefault();
  const name = byId('name').value.trim();
  if (/^[a-z0-9][a-z0-9._+-]{0,79}$/.test(name)) void apk(['add', name]);
};
byId('update').onclick = () => void apk(['update']);
byId('upgrade').onclick = () => {
  if (active && mirror && !busy && !stopping && saveWarning.hidden) upgradeDialog.showModal();
};
byId('upgrade-confirm').onclick = () => {
  if (!upgradeDialog.open) return;
  upgradeDialog.close();
  void apk(['upgrade', '--update-cache']);
};

// Only a read-only, exact release image is mounted; all mutable state is on
// unkernel's ext4 data disk. A memory-backed fallback would silently lose work.
async function openGuest() {
  status(t('Starting Linux…', 'جارٍ تشغيل لينكس…'));
  const capabilities = await checkSupport();
  if (!capabilities.ok || !navigator.locks) {
    failure(t('Update Android System WebView: WebAssembly JSPI and Web Locks are required.',
              'حدّث Android System WebView. يلزم دعم WebAssembly JSPI وWeb Locks.'));
    phase('unsupported');
    return;
  }
  await navigator.locks.request('fandroid.vm.1', {ifAvailable: true}, async lock => {
    if (!lock) throw new Error('locked');
    const [kernel, image] = await Promise.all([
      WebAssembly.compileStreaming(fetch('unkernel.wasm')),
      fetch('alpine.erofs').then(r => r.arrayBuffer()).then(b => new Uint8Array(b)),
    ]);
    const distro = {
      size: image.length, readOnly: true, flags: 1,
      read(off, slices) {
        for (const v of slices) {
          if (off < 0 || off + v.length > image.length) throw new Error('image read out of range');
          v.set(image.subarray(off, off + v.length));
          off += v.length;
        }
      },
      write() { throw new Error('immutable image'); }
    };
    const log = () => {};
    const boot = bundledBoot(kernel);
    disk = await openDataDisk({
      template: boot.datadisk, name: 'fandroid-alpine', version: 'v1', size: 2 ** 30, log,
      onError() {
        failedWrite = true;
        ++syncAttempt;
        showSaveState('failed');
        failure(t('Cannot save to disk. Free up space before stopping Linux.', 'تعذر الحفظ. وفّر مساحة قبل إيقاف لينكس.'));
      }
    });
    if (!disk.persistent) throw new Error('nonpersistent disk');
    // No Wisp proxy, Android bridge, host files, camera, microphone or generic networking.
    const net = mirror ? fetchRoutes(undefined, {'apk.fandroid.invalid': req => {
      const url = new URL(req.url);
      if (req.method !== 'GET' || url.search || !/^\/alpine\/v3\.24\/(main|community)\/aarch64\/(?:APKINDEX\.tar\.gz|[a-zA-Z0-9][a-zA-Z0-9._+-]{0,180}\.apk)$/.test(url.pathname))
        return new Response(null, {status: 403});
      return fetch('/mirror' + url.pathname, {signal: req.signal, credentials: 'omit', redirect: 'error', cache: 'no-store'});
    }}) : undefined;
    vm = await createKernel({kernel, cmdline: boot.cmdline + ' quiet', distro, disks: [disk], net, memoryMiB: 192, log});
    const current = vm;
    started = true;
    exitDone = current.exited.then(async () => {
      active = false;
      vm = null;
      byId('packages').disabled = true;
      retrySave.disabled = true;
      await disk.store?.close();
      if (!stopping) {
        phase('ended');
        status(t('Linux stopped', 'توقف لينكس'));
      }
    });
    vm.resize(term.cols, term.rows);
    void vm.output.pipeTo(new WritableStream({
      write(bytes) { return new Promise(resolve => term.write(bytes, resolve)); }
    })).catch(() => {});
    if (mirror) {
      // This HTTP name is virtual. Only our HTTPS Alpine proxy can resolve it.
      // Bind the list for this boot only, preserving any user repositories on disk.
      const configure = await vm.exec('/bin/sh', ['-ec',
        'printf "%s\\n" http://apk.fandroid.invalid/alpine/v3.24/main http://apk.fandroid.invalid/alpine/v3.24/community > /run/fandroid-repos; mount -o bind /run/fandroid-repos /etc/apk/repositories'
      ], {user: 'root'});
      if (stopping) { await exitDone; return; }
      if (configure.exitCode !== 0) throw new Error('mirror');
    }
    const overlay = await vm.exec('/bin/sh', ['-ec', 'test -d /data/distros/alpine/upper && grep -q " / overlay " /proc/mounts']);
    if (stopping) { await exitDone; return; }
    if (overlay.exitCode !== 0) throw new Error('overlay');
    active = true;
    byId('packages').disabled = false;
    phase('active');
    if (saveWarning.hidden) status(runningLabel);
    else showSaveState('failed');
    await exitDone;
  });
}
openGuest().catch(async e => {
  if (vm) await vm.stop();
  if (exitDone) await exitDone;
  else if (disk) await disk.store?.close().catch(() => {});
  phase('error');
  status(t('Could not start Linux', 'تعذر تشغيل لينكس'));
  failure(e.message === 'locked'
    ? t('This guest is already open. Close its other session first.', 'هذا النظام مفتوح بالفعل. أغلق الجلسة الأخرى أولاً.')
    : t('Check free space and update Android System WebView, then retry. Your saved disk has not been reset.',
        'تحقق من المساحة وحدّث Android System WebView ثم أعد المحاولة. لم يُحذف القرص المحفوظ.'));
});
