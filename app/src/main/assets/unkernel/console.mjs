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
    install: 'تثبيت', update: 'تحديث الفهرس', upgrade: 'ترقية الكل'
  })) byId(id).textContent = text;
  for (const [id, text] of Object.entries({left: 'يسار', right: 'يمين', up: 'فوق', down: 'أسفل', enter: 'إدخال', close: 'إغلاق'})) {
    byId(id).setAttribute('aria-label', text);
  }
}
const status = text => { byId('status').textContent = text; };
const failure = text => { byId('message').hidden = false; byId('message').textContent = text; };
const phase = name => { document.title = name; document.body.dataset.phase = name; };
const manager = byId('manager');
const panel = byId('response');
const keys = {esc: '\x1b', tab: '\t', left: '\x1b[D', up: '\x1b[A', down: '\x1b[B', right: '\x1b[C', enter: '\r'};
const term = new Terminal({
  theme: {background: '#101617', foreground: '#ecf5f3', cursor: '#82dec7', green: '#82dec7',
          blue: '#92c7f7', brightBlue: '#a9cff9', selectionBackground: '#39645c'},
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
let exitDone;
term.onResize(({cols, rows}) => vm?.resize(cols, rows));
const setCtrl = enabled => { ctrl = enabled; byId('ctrl').setAttribute('aria-pressed', String(enabled)); };
const input = data => {
  if (!vm || stopping) return;
  if (ctrl) {
    if (/^[a-zA-Z@\[\\\]\^_]$/.test(data)) data = String.fromCharCode(data.charCodeAt(0) & 31);
    setCtrl(false);
  }
  vm.write(data);
};
term.onData(input);
for (const button of document.querySelectorAll('footer button')) {
  button.onpointerdown = e => e.preventDefault();
  button.onclick = () => {
    if (button.id === 'ctrl') setCtrl(!ctrl);
    else input(keys[button.id]);
    term.focus();
  };
}
const sync = async () => {
  if (!vm) return false;
  const result = await vm.sync({timeout: 7000}).catch(() => false);
  if (result && failedWrite) {
    failedWrite = false;
    byId('message').hidden = true;
  }
  return result;
};
document.addEventListener('visibilitychange', () => {
  if (document.hidden && vm && !stopping) void sync();
});
window.requestSyncAndStop = async () => {
  if (stopping) return;
  if (!vm) { phase('off'); return; }
  if (busy) { phase('busy'); return; }
  stopping = true;
  phase('sync');
  status(t('Saving changes…', 'جارٍ حفظ التغييرات…'));
  if (!await sync()) {
    stopping = false;
    phase('unsaved');
    status(t('Save failed', 'تعذر الحفظ'));
    return;
  }
  await vm.stop();
  await exitDone;
  phase('off');
};
window.syncDisk = sync;
const activeLabel = () => mirror ? t('Alpine · Packages on', 'ألباين · الحزم مفعّلة') : t('Alpine · Offline', 'ألباين · بلا شبكة');
const packButtons = ['install', 'update', 'upgrade'];
byId('about').textContent = mirror
  ? t('Install Linux tools from Alpine main and community, not Android apps. Upgrades affect this guest only.',
      'ثبّت أدوات لينكس من مستودعات ألباين، وليس تطبيقات أندرويد. الترقيات تخص هذا النظام فقط.')
  : t('This session is offline. Stop it and enable Alpine package downloads to install tools.',
      'هذه الجلسة بلا شبكة. أوقفها وفعّل تنزيل حزم ألباين لتثبيت الأدوات.');
if (!mirror) {
  byId('add').hidden = true;
  byId('upgrade').parentNode.style.display = 'none';
}
byId('packages').onclick = () => manager.showModal();
byId('close').onclick = () => manager.close();
window.closeManager = () => {
  if (!manager.open) return false;
  manager.close();
  return true;
};
manager.onclose = () => term.focus();
let confirmUpgrade = false;
const upgradeLabel = byId('upgrade').textContent;
const disarm = () => { confirmUpgrade = false; byId('upgrade').textContent = upgradeLabel; };
manager.addEventListener('close', disarm);
async function apk(args) {
  if (!vm || !mirror || busy || stopping) return;
  disarm();
  busy = true;
  packButtons.forEach(id => { byId(id).disabled = true; });
  panel.textContent = '$ apk ' + args.join(' ') + '\n' + t('Working…', 'جارٍ التنفيذ…');
  status(t('Installing packages…', 'جارٍ تنفيذ العملية…'));
  try {
    const result = await vm.exec('/sbin/apk', ['--no-progress', ...args], {user: 'root', timeout: 180000});
    const saved = await sync();
    const outcome = result.exitCode === 0
      ? (saved ? t('Saved', 'تم الحفظ') : t('Sync pending', 'الحفظ معلّق'))
      : t('Command failed', 'تعذر تنفيذ الأمر');
    panel.textContent = [outcome, result.stdout.slice(-2500), result.stderr.slice(-1500)].filter(Boolean).join('\n');
  } catch {
    panel.textContent = t('Package action failed. Check the network and try again.', 'فشلت العملية. تحقق من الاتصال وحاول مجدداً.');
  } finally {
    busy = false;
    packButtons.forEach(id => { byId(id).disabled = false; });
    status(activeLabel());
    if (vm) phase('active');
  }
}
byId('add').onsubmit = e => {
  e.preventDefault();
  const name = byId('name').value.trim();
  if (/^[a-z0-9][a-z0-9._+-]{0,79}$/.test(name)) void apk(['add', name]);
};
byId('update').onclick = () => void apk(['update']);
byId('upgrade').onclick = () => {
  if (confirmUpgrade) void apk(['upgrade', '--update-cache']);
  else { confirmUpgrade = true; byId('upgrade').textContent = t('Confirm upgrade', 'تأكيد الترقية'); }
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
    exitDone = current.exited.then(async () => {
      vm = null;
      byId('packages').disabled = true;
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
      if (configure.exitCode !== 0) throw new Error('mirror');
    }
    const overlay = await vm.exec('/bin/sh', ['-ec', 'test -d /data/distros/alpine/upper && grep -q " / overlay " /proc/mounts']);
    if (overlay.exitCode !== 0) throw new Error('overlay');
    byId('packages').disabled = false;
    phase('active');
    status(activeLabel());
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
