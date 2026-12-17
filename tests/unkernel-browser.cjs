// SPDX-License-Identifier: GPL-3.0-only
// From repository root, after running scripts/prepare_unkernel.py app/build/generated/unkernelAssets:
// node tests/unkernel-browser.cjs <directory with pinned unkernel.wasm and alpine.erofs> [chromium]
// Requires playwright, JSPI-capable Chromium, curl and access to the official Alpine CDN.
const { chromium } = require('playwright');
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { execFile } = require('node:child_process');
const run = require('node:util').promisify(execFile);
const stage = process.argv[2];
const origin = 'https://unkernel.fandroid.invalid';
const mirror = /^\/mirror\/alpine\/v3\.24\/(main|community)\/aarch64\/(?:APKINDEX\.tar\.gz|[a-zA-Z0-9][a-zA-Z0-9._+-]{0,180}\.apk)$/;
const root = 'app/src/main/assets/unkernel/';
const generated = 'app/build/generated/unkernelAssets/unkernel/';
const pins = {
  'unkernel.wasm': '462be42ae29e3b0797dbb49fd55bf1a092d8b7f31c4dcd781c42038edd52d61b',
  'alpine.erofs': '562fe5903b78ff621cb06ba89c16a07a62eb951fbbad3a2873975a09541c28bc'
};
const mime = {mjs: 'application/javascript', wasm: 'application/wasm', html: 'text/html', css: 'text/css'};
async function main() {
  const browser = await chromium.launch({headless: true, executablePath: process.argv[3], args: ['--disable-gpu']});
  try {
    const page = await browser.newPage({viewport: {width: 394, height: 697}, deviceScaleFactor: 2, hasTouch: true});
    page.on('pageerror', console.error);
    page.on('console', message => { if (message.type() === 'error') console.error(message.text()); });
    let online = true;
    let network = 0;
    await page.route('**/*', async route => {
      const url = new URL(route.request().url());
      assert.equal(url.origin, origin);
      const file = url.pathname.slice(1);
      if (mirror.test(url.pathname)) {
        assert.ok(online, 'No network in offline guest');
        network++;
        const href = 'https://dl-cdn.alpinelinux.org' + url.pathname.slice(7);
        console.log('GET', href);
        try {
          const {stdout} = await run('curl', ['--max-time', '45', '-fsS', href], {encoding: 'buffer', maxBuffer: 32 << 20});
          return route.fulfill({body: stdout, contentType: 'application/octet-stream'});
        } catch (e) {
          console.error(e.message);
          return route.fulfill({status: 502});
        }
      }
      assert.match(file, /^[A-Za-z0-9.-]+$/);
      let body;
      if (Object.hasOwn(pins, file)) {
        body = fs.readFileSync(path.join(stage, file));
        assert.equal(crypto.createHash('sha256').update(body).digest('hex'), pins[file]);
      } else {
        body = fs.readFileSync((fs.existsSync(root + file) ? root : generated) + file);
      }
      // Test-only readout of xterm's displayed buffer, without a guest or Android bridge.
      if (file === 'console.mjs') {
        body = body.toString()
          .replace('openGuest().catch(async e => {', 'openGuest().catch(async e => {console.error(e.stack);')
          .replace('const current = vm;', [
            'const current = vm;',
            'const realWrite = vm.write.bind(vm), realSync = vm.sync.bind(vm), realExec = vm.exec.bind(vm);',
            'window.bootAcceptedInput = false;',
            'vm.write = () => { window.bootAcceptedInput = true; };',
            'input("x");',
            'window.ptyWrites = [];',
            'vm.write = data => { window.ptyWrites.push(data); return realWrite(data); };',
            'window.stallSync = () => { vm.sync = () => new Promise(() => {}); };',
            'window.restoreSync = () => { vm.sync = realSync; };',
            'window.holdNextSync = () => { vm.sync = () => { vm.sync = realSync; return new Promise(resolve => { window.releaseSync = resolve; }); }; };',
            'window.rejectNextSync = () => { vm.sync = () => { vm.sync = realSync; return Promise.reject(new Error("fixture: sync rejected")); }; };',
            'window.diskError = () => disk.onError(new Error("fixture: disk full"));',
            'window.apkCalls = 0;',
            'vm.exec = (cmd, ...args) => { if (cmd === "/sbin/apk") window.apkCalls++; return realExec(cmd, ...args); };',
            'window.failNextSync = () => { vm.sync = () => { vm.sync = realSync; return Promise.resolve(false); }; };',
            'window.rejectNextApk = () => { vm.exec = (cmd, ...args) => { if (cmd !== "/sbin/apk") return realExec(cmd, ...args); vm.exec = realExec; return Promise.reject(new Error("fixture: package command rejected")); }; };'
          ].join('\n')) +
          '\nwindow.screenText=()=>Array.from({length:term.buffer.active.length},(_,i)=>term.buffer.active.getLine(i).translateToString(true)).join("\\n");';
      }
      return route.fulfill({body, contentType: mime[file.split('.').pop()] || 'application/octet-stream'});
    });
    async function boot(language = 'en') {
      await page.goto(origin + '/index.html?packages=' + (online ? 'on' : 'off') + '&lang=' + language);
      await page.waitForFunction(() => document.title !== 'boot');
      assert.equal(await page.title(), 'active', await page.locator('#message').textContent());
      assert.equal(await page.evaluate(() => window.bootAcceptedInput), false);
    }
    async function command(input, expected) {
      await page.locator('.xterm-helper-textarea').focus();
      await page.keyboard.type(input);
      await page.keyboard.press('Enter');
      await page.waitForFunction(s => window.screenText().includes(s), expected);
      console.log(await page.evaluate(() => window.screenText().trim().slice(-200)));
    }
    const dockIds = ['esc', 'tab', 'ctrl', 'left', 'up', 'down', 'right', 'extra-keys'];
    const inputFocused = () => page.locator('.xterm-helper-textarea').evaluate(el => document.activeElement === el);
    const sent = () => page.evaluate(() => window.ptyWrites.length);
    async function dockGeometry(width) {
      const boxes = [];
      for (const id of dockIds) {
        const key = await page.locator('#' + id).boundingBox();
        assert.ok(key && key.x >= 0 && key.x + key.width <= width + 0.02 &&
          key.width >= 40 && key.height >= 48, 'visible and directly tappable: ' + id);
        boxes.push(key);
      }
      for (let i = 1; i < boxes.length; i++) {
        assert.ok(boxes[i].y > boxes[i - 1].y || boxes[i].x > boxes[i - 1].x,
          'left-to-right physical key positions at width ' + width);
      }
      return boxes;
    }
    async function checkEnterAnchor(right) {
      const sendKey = await page.locator('#enter').boundingBox();
      const toggle = await page.locator('#extra-keys').boundingBox();
      assert.ok(Math.abs(sendKey.x - right.x) < 0.1 && sendKey.x + sendKey.width <= toggle.x + 0.1,
        'Enter stays immediately left of the disclosure column, never in the native Alt slot');
      assert.ok(sendKey.height >= 48 && sendKey.width >= 37);
      assert.ok(await page.locator('#enter').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
    }
    async function verifyDisclosureAndEnter() {
      const expand = page.getByRole('button', {name: 'Show extra keys', exact: true});
      const collapse = page.getByRole('button', {name: 'Hide extra keys', exact: true});
      const toggle = page.locator('#extra-keys');
      const enter = page.getByRole('button', {name: 'Enter', exact: true});
      const ctrl = page.locator('#ctrl');
      const width = page.viewportSize().width;
      assert.deepEqual(await page.locator('#keys-primary button').evaluateAll(keys => keys.map(key => key.id)), dockIds);
      assert.ok(await enter.isHidden());
      const positions = await dockGeometry(width);
      const terminal = page.locator('.xterm-helper-textarea');
      await terminal.focus();
      await page.keyboard.type('echo $((53 * 53))');
      await page.click('#ctrl');
      assert.equal(await ctrl.getAttribute('aria-pressed'), 'true');
      const drafted = await sent();
      const executed = () => page.evaluate(() => window.screenText().split('\n').some(line => line.trim() === '2809'));
      assert.equal(await executed(), false);

      await expand.tap();
      assert.ok(await enter.isVisible());
      await checkEnterAnchor(positions.at(-2));
      assert.equal(await toggle.getAttribute('aria-expanded'), 'true');
      assert.equal(await ctrl.getAttribute('aria-pressed'), 'true');
      assert.deepEqual(await dockGeometry(width), positions);
      assert.ok(await inputFocused());
      await collapse.click();
      assert.ok(await enter.isHidden());
      assert.ok(await inputFocused());
      await page.locator('#enter').evaluate(button => button.click());
      assert.equal(await sent(), drafted, 'Touch/mouse disclosure and hidden Enter must not reach vm.write');
      assert.equal(await executed(), false, 'Opening extras must not execute the in-progress line');
      await page.click('#ctrl'); // leave the drafted line unmodified, clear the one-shot modifier
      assert.equal(await ctrl.getAttribute('aria-pressed'), 'false');

      await toggle.focus();
      await toggle.press('Enter');
      assert.equal(await toggle.getAttribute('aria-expanded'), 'true');
      assert.ok(await toggle.evaluate(button => document.activeElement === button));
      assert.equal(await sent(), drafted, 'Keyboard activation of disclosure is not terminal Enter');
      assert.equal(await executed(), false);
      // Record the synchronous PTY delta at the end of this actual click. Once
      // Playwright regains control, the shell may have queried xterm for cursor
      // position already; that reply is not a second user keystroke.
      await enter.evaluate((button, start) => button.addEventListener('click', () => {
        window.atEnter = window.ptyWrites.slice(start);
      }, {once: true}), drafted);
      await enter.click();
      assert.deepEqual(await page.evaluate(() => window.atEnter), ['\r']);
      assert.ok(await inputFocused());
      await page.waitForFunction(() => window.screenText().split('\n').some(line => line.trim() === '2809'));
      // The new prompt performs its normal xterm status exchange after command output.
      await page.waitForFunction(() => window.screenText().trim().endsWith('⇒'));
      const afterInput = await page.evaluate(start => window.ptyWrites.slice(start), drafted);
      assert.equal(afterInput[0], '\r');
      assert.deepEqual(afterInput.slice(1).filter(data => !/^\x1b\[\d+;\d+R$/.test(data)), [],
        'No extra input beyond xterm cursor status responses');
      const afterCommand = await sent();
      await page.screenshot({path: path.join(stage, 'unkernel-dock-expanded.png')});
      await collapse.click();
      assert.equal(await sent(), afterCommand, 'Closing extras must not write to the guest');
      console.log('PASS: disclosure preserves focus, physical geometry, draft and modifier; explicit Enter alone sends CR');
    }
    async function verifyVeryShortDock() {
      const original = page.viewportSize();
      const toggle = page.locator('#extra-keys');
      const enter = page.locator('#enter');
      for (const size of [{width: 320, height: 180}, {width: 300, height: 250}]) {
        await page.setViewportSize(size);
        await page.locator('.xterm-helper-textarea').focus();
        const main = page.locator('#surface');
        const before = await main.boundingBox();
        const dock = await page.locator('footer').boundingBox();
        const anchor = await toggle.boundingBox();
        const right = await page.locator('#right').boundingBox();
        const written = await sent();
        assert.ok(dock.height <= 60 && before.height >= 38, 'one row leaves the terminal usable at ' + JSON.stringify(size));
        assert.ok(dock.y + dock.height <= size.height + 0.02);
        assert.ok(await enter.isHidden());
        assert.ok(await page.locator('#tab').isVisible());
        await toggle.tap();
        assert.ok(await enter.isVisible());
        assert.ok(await page.locator('#tab').isHidden());
        assert.deepEqual(await toggle.boundingBox(), anchor);
        assert.deepEqual(await main.boundingBox(), before);
        const sendKey = await enter.boundingBox();
        await checkEnterAnchor(right);
        assert.equal(sendKey.y, anchor.y);
        const pageKeys = await page.locator('#keys-extra button').evaluateAll(keys =>
          keys.map(key => { const r = key.getBoundingClientRect(); return {x: r.x, y: r.y, r: r.right, h: r.height}; }));
        assert.equal(pageKeys.length, 7);
        assert.ok(pageKeys.every(key => key.x >= 0 && key.r <= anchor.x + 0.02 && key.y === anchor.y && key.h >= 48));
        assert.ok(await inputFocused());
        await toggle.tap();
        assert.ok(await enter.isHidden());
        assert.equal(await sent(), written, 'short dock disclosure must not write guest input');
      }
      await page.setViewportSize(original);
      console.log('PASS: 320×180 and 300×250 viewports preserve terminal height and anchored disclosure');
    }
    async function stop() {
      await page.evaluate(() => window.requestSyncAndStop());
      assert.equal(await page.title(), 'off');
    }
    await boot();
    assert.equal(await page.locator('#status').innerText(), 'Alpine VM');
    assert.equal(await page.locator('#network').innerText(), 'Package downloads allowed');
    await verifyDisclosureAndEnter();
    await verifyVeryShortDock();
    await command('echo $((37 * 37)) > ~/persist; cat ~/persist', '1369');
    await page.click('#packages');
    await page.click('#update');
    await page.waitForFunction(() => !document.getElementById('install').disabled, null, {timeout: 185000});
    console.log(await page.locator('#response').innerText());
    assert.equal(await page.locator('#response').innerText(), 'Package index refreshed');
    const retry = page.getByRole('button', {name: 'Retry save', exact: true});
    const response = page.locator('#response');
    const saved = page.locator('#saved');
    const saveStatus = page.locator('#save-status');
    const done = page.locator('#done');
    async function expectSessionOnly() {
      assert.equal(await response.innerText(), 'tree · This session only');
      assert.ok(await saved.isHidden() && await done.isHidden());
      assert.ok(await page.locator('#another').isHidden());
      assert.ok(await saveStatus.isVisible());
    }
    await page.fill('#name', 'tree');
    await page.evaluate(() => window.holdNextSync());
    await page.click('#install');
    await page.waitForFunction(() => !!window.releaseSync, null, {timeout: 185000});
    await expectSessionOnly();
    assert.match(await saveStatus.innerText(), /Saving changes/);
    assert.ok(await retry.isHidden());
    const calls = await page.evaluate(() => window.apkCalls);
    const beforeUpgrade = network;
    await page.evaluate(() => window.releaseSync(false));
    await retry.waitFor();
    await expectSessionOnly();
    assert.match(await saveStatus.innerText(), /Disk save not confirmed/);
    assert.deepEqual(await page.locator('#manager .primary:visible').evaluateAll(keys => keys.map(key => key.id)), ['retry-save']);
    const log = page.locator('#command-output');
    assert.ok(await log.isHidden());
    await page.click('#details-label');
    const transcript = await log.innerText();
    assert.match(transcript, /Installing tree/);
    await page.click('#details-label');
    assert.ok(network > 0);
    await page.screenshot({path: path.join(stage, 'unkernel-packages-unsaved.png')});
    assert.ok(await page.evaluate(() => window.closeManager()));
    assert.equal(await page.locator('#status').innerText(), 'Save not confirmed');
    await page.click('#packages');
    await expectSessionOnly();
    await page.evaluate(() => window.rejectNextSync());
    await retry.tap();
    await retry.waitFor();
    await expectSessionOnly();
    // A late success from an older save cannot override a newer failure.
    await page.evaluate(() => {
      window.holdNextSync();
      window.oldSync = window.syncDisk();
    });
    await page.evaluate(async () => {
      window.failNextSync();
      await window.syncDisk();
      window.releaseSync(true);
      await window.oldSync;
    });
    await expectSessionOnly();
    await retry.tap();
    await done.waitFor();
    assert.match(await response.innerText(), /^Installed tree \S+$/);
    assert.equal(await saved.innerText(), 'Saved to disk');
    assert.ok(await saved.isVisible() && await saveStatus.isHidden());
    assert.equal(await log.textContent(), transcript);
    assert.equal(await page.evaluate(() => window.apkCalls), calls, 'Retry must not re-run apk');
    assert.equal(network, beforeUpgrade);
    await page.screenshot({path: path.join(stage, 'unkernel-packages.png')});
    console.log('PASS: session-only install, close/reopen, rejected sync, stale result and real disk retry without rerunning apk');
    await done.click();
    assert.ok(await page.locator('#manager').isHidden());
    await page.click('#packages');
    await page.evaluate(() => window.diskError());
    assert.ok(await saved.isHidden() && await response.isHidden() && await done.isHidden());
    assert.ok(await page.locator('#details-label').isVisible(), 'Earlier transcript remains available');
    await retry.click();
    await done.waitFor();
    await page.click('#another');
    assert.equal(await page.locator('#name').inputValue(), '');
    assert.equal(await page.evaluate(() => document.activeElement.id), 'name');
    assert.equal(network, beforeUpgrade);
    assert.ok(await page.locator('#package-result').isHidden());
    await page.evaluate(() => window.rejectNextApk());
    await page.fill('#name', 'tree');
    await page.click('#install');
    await page.waitForFunction(() => !document.getElementById('install').disabled);
    const interrupted = await response.innerText();
    assert.equal(interrupted, 'Package action interrupted');
    await page.evaluate(() => window.diskError());
    assert.match(await saveStatus.innerText(), /free up space/);
    await retry.tap();
    await saveStatus.waitFor({state: 'hidden'});
    assert.equal(await response.innerText(), interrupted, 'A disk retry must not convert apk errors into success');
    assert.ok(await saved.isHidden() && await done.isHidden());
    assert.ok(await page.locator('#message').isHidden());
    const confirm = page.getByRole('dialog', {name: 'Upgrade all packages?'});
    await page.click('#upgrade');
    assert.ok(await confirm.isVisible());
    assert.match(await confirm.innerText(), /Android apps and other environments stay unchanged/);
    assert.equal(await page.evaluate(() => document.activeElement.id), 'upgrade-cancel');
    await confirm.getByRole('button', {name: 'Cancel', exact: true}).click();
    assert.ok(await confirm.isHidden());
    assert.equal(network, beforeUpgrade);
    assert.equal(await page.locator('#response').innerText(), interrupted);
    await page.click('#upgrade');
    assert.ok(await page.evaluate(() => window.closeManager()));
    assert.ok(await confirm.isHidden());
    assert.ok(await page.locator('#manager').isVisible());
    assert.equal(network, beforeUpgrade);
    await page.click('#upgrade');
    await page.evaluate(() => window.failNextSync());
    await confirm.getByRole('button', {name: 'Upgrade all', exact: true}).click();
    assert.ok(await confirm.isHidden());
    await page.waitForFunction(() => !document.getElementById('upgrade').disabled, null, {timeout: 185000});
    assert.equal(await response.innerText(), 'Package upgrades · This session only');
    assert.ok(await saved.isHidden() && await done.isHidden());
    await retry.tap();
    await saved.waitFor();
    console.log(await response.innerText());
    assert.match(await page.locator('#response').innerText(), /^(Upgraded \d+ packages?|Package upgrade complete)$/);
    await page.fill('#name', 'fandroid-nonexistent-fixture-package-0');
    await page.click('#install');
    await page.waitForFunction(() => !document.getElementById('install').disabled, null, {timeout: 185000});
    assert.equal(await page.locator('#response').innerText(), 'Package action failed');
    assert.ok(await page.locator('#command-output').isHidden());
    await page.click('#details-label');
    assert.match(await page.locator('#command-output').innerText(), /no such package/);
    assert.ok(await page.evaluate(() => window.closeManager()));
    await stop();
    await boot('ar');
    await page.click('#packages');
    await page.fill('#name', 'tree');
    await page.evaluate(() => window.failNextSync());
    await page.click('#install');
    const arabicRetry = page.getByRole('button', {name: 'إعادة محاولة الحفظ', exact: true});
    await arabicRetry.waitFor({timeout: 185000});
    assert.match(await response.innerText(), /^\u2066tree\u2069 · لهذه الجلسة فقط$/);
    assert.match(await saveStatus.innerText(), /لم يتأكد الحفظ على القرص/);
    assert.ok(await saved.isHidden() && await done.isHidden());
    await page.screenshot({path: path.join(stage, 'unkernel-packages-unsaved-ar.png')});
    await arabicRetry.tap();
    await done.waitFor();
    assert.equal(await saved.innerText(), 'حُفظت التغييرات على القرص');
    assert.ok(await saveStatus.isHidden());
    await done.click();
    await stop();
    console.log('PASS: Arabic session-only result, retry and confirmed save');
    online = false;
    await boot();
    assert.equal(await page.locator('#status').innerText(), 'Alpine VM');
    assert.equal(await page.locator('#network').innerText(), 'Network off');
    await command('cat ~/persist; tree --version', 'tree v');
    assert.ok(await page.evaluate(() => window.screenText().includes('1369')));
    await command('uname -sr; cat /etc/alpine-release', '3.24.4');
    await command('mkdir -p notes; mv persist notes/; tree notes', '1 file');
    await page.waitForFunction(() => window.screenText().trim().endsWith('⇒'));
    await page.screenshot({path: path.join(stage, 'unkernel-console.png')});
    await page.click('#packages');
    assert.ok(await page.locator('#add').isHidden());
    assert.ok(await page.locator('#maintenance').isHidden());
    const requested = network;
    const reviewDownloads = page.getByRole('button', {name: 'Review restart for packages', exact: true});
    await page.screenshot({path: path.join(stage, 'unkernel-offline.png')});
    await reviewDownloads.evaluate(el => el.click());
    assert.equal(await page.title(), 'active', 'scripts cannot approve or initiate a review');
    for (let repeat = 0; repeat < 2; repeat++) {
      await reviewDownloads.tap();
      assert.equal(await page.title(), 'downloads');
      await page.evaluate(() => window.acknowledgePackageReview());
      assert.equal(await page.title(), 'active');
      assert.ok(await page.locator('#add').isHidden());
      assert.equal(network, requested);
    }
    assert.ok(await page.evaluate(() => window.closeManager()));
    await stop();
    await page.setViewportSize({width: 338, height: 420});
    await page.goto(origin + '/index.html?packages=off&lang=ar&reader=on');
    await page.waitForFunction(() => document.title === 'active');
    assert.equal(await page.locator('html').getAttribute('dir'), 'rtl');
    assert.equal(await page.locator('main').getAttribute('dir'), 'ltr');
    assert.equal(await page.locator('#status').innerText(), 'ألباين الافتراضي');
    assert.equal(await page.locator('#network').innerText(), 'بلا شبكة');
    const arabicExpand = page.getByRole('button', {name: 'إظهار المفاتيح الإضافية', exact: true});
    const arabicCollapse = page.getByRole('button', {name: 'إخفاء المفاتيح الإضافية', exact: true});
    const arabicEnter = page.getByRole('button', {name: 'إدخال', exact: true});
    assert.equal(await page.locator('footer').getAttribute('dir'), 'ltr');
    await page.waitForFunction(() => window.screenText().trim().endsWith('⇒'));
    const beforeArabicDock = await sent();
    for (const width of [300, 320, 338, 360, 376, 411, 820]) {
      await page.setViewportSize({width, height: 420});
      assert.ok(await page.locator('footer').evaluate(el => el.scrollWidth <= el.clientWidth));
      const positions = await dockGeometry(width);
      await arabicExpand.click();
      assert.ok(await arabicEnter.isVisible());
      assert.deepEqual(await dockGeometry(width), positions);
      assert.ok(await page.locator('footer').evaluate(el => el.scrollWidth <= el.clientWidth));
      await checkEnterAnchor(positions.at(-2));
      const enter = await arabicEnter.boundingBox();
      assert.ok(enter.x < positions.at(-1).x && enter.y < positions.at(-1).y);
      await arabicCollapse.click();
      assert.ok(await arabicEnter.isHidden());
    }
    assert.equal(await sent(), beforeArabicDock, 'Arabic disclosure does not write to the guest');
    await page.setViewportSize({width: 338, height: 420});
    await command('cat notes/persist', '1369');
    await page.screenshot({path: path.join(stage, 'unkernel-ar.png')});
    await arabicExpand.tap();
    await page.screenshot({path: path.join(stage, 'unkernel-dock-expanded-ar.png')});
    await arabicCollapse.tap();
    await page.evaluate(() => window.stallSync());
    await page.evaluate(() => window.requestSyncAndStop());
    assert.equal(await page.title(), 'unsaved');
    await command('echo $((59 * 59))', '3481');
    await page.evaluate(() => window.restoreSync());
    await stop();
    console.log('PASS: boot input blocked; hung sync timed out, input recovered and retry saved the disk');
    console.log('PASS: console input, apk update/add/upgrade, sync, offline reboot, persisted files, Arabic and screen reader mode');
  } finally {
    await browser.close();
  }
}
main().catch(e => { console.error(e); process.exitCode = 1; });
