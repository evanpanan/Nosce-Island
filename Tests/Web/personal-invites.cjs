const assert = require('node:assert/strict');
const path = require('node:path');
const {chromium} = require('playwright');
const {headers} = require('../../vercel.json');
const mac = require('../../public/site-assets/mac-release.json');
const android = require('../../public/site-assets/android-release.json');
const site = 'https://island.nosce.xyz';
const api = 'https://www.nosce.xyz/api/island/invitations';
const csp = headers.find(rule => rule.source.endsWith(')/invite')).headers
  .find(header => header.key === 'Content-Security-Policy').value;

(async () => {
  const browser = await chromium.launch({headless:true,
    ...(process.env.CHROMIUM_PATH ? {executablePath:process.env.CHROMIUM_PATH} : {})});
  try {
    const page = await browser.newPage({locale:'zh-CN', viewport:{width:375,height:900}});
    page.setDefaultTimeout(4000);
    await page.context().addCookies([{name:'nosce_user_session',value:'test',httpOnly:true,
      url:'https://www.nosce.xyz',secure:true,sameSite:'Lax'}]);
    const first = '012345abcdef', second = 'fedcba543210';
    let items = [{label:'Mac',code:first},{label:'Android',code:second}];
    let pending, calls = 0;
    await page.route('**/*', async route => {
      const request = route.request(), url = new URL(request.url());
      if (request.url() === 'https://www.nosce.xyz/api/island/session?profile=1') {
        return route.fulfill({headers:{'Access-Control-Allow-Origin':site,
          'Access-Control-Allow-Credentials':'true'}, json:{authenticated:items.length > 0}});
      }
      if (request.url() === api) {
        calls++;
        assert.equal(request.method(),'POST');
        assert.equal(await request.headerValue('cookie'),'nosce_user_session=test');
        assert.equal(await request.headerValue('origin'),site);
        if (pending) await pending;
        return route.fulfill({headers:{'Access-Control-Allow-Origin':site,
          'Access-Control-Allow-Credentials':'true'}, json:{invitations:items}});
      }
      if (url.origin !== site) return route.abort();
      const invite = url.pathname.endsWith('/invite');
      return route.fulfill({
        path:path.join(__dirname,'../../public',url.pathname,invite ? 'index.html' : ''),
        headers:invite ? {'Content-Security-Policy':csp} : {}
      });
    });
    const host = site + '/zh/invite';
    await page.goto(host);
    await page.waitForSelector('#qr');
    await page.waitForSelector('.site-account[data-session=active]');
    assert.equal(await page.inputValue('#entry'),first);
    assert.equal(await page.inputValue('#share-url'),site+'/invite?invite='+first);
    const qr = () => page.locator('#qr').evaluate(canvas => canvas.toDataURL());
    const original = await qr();
    await page.click('#devices button:last-child');
    assert.equal(await page.inputValue('#share-url'),site+'/invite?invite='+second);
    assert.notEqual(await qr(),original);
    assert.equal(page.url(),host);
    assert(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    await page.click('#edit');
    assert.equal(await page.inputValue('#entry'),'');
    // Exercise the committed static pages, including the unprefixed Chinese entry.
    for (const prefix of ['', '/zh', '/en', '/fr', '/ko', '/es']) {
      const invitePath = prefix + '/invite';
      await page.goto(site + invitePath + '?invite=' + second);
      assert.equal(new URL(page.url()).pathname, invitePath, 'Unexpected invite redirect');
      assert.equal(await page.getAttribute('#open-island','href'),'nosceisland://invite/'+second);
      // Platform order depends on the visitor's device.
      const dmg = page.locator('#platforms a#mac-link');
      const apk = page.locator('#platforms a[download]');
      assert.ok(await dmg.isVisible(), invitePath + ' Mac link');
      assert.ok(await apk.isVisible(), invitePath + ' Android link');
      assert.equal(await dmg.getAttribute('href'), mac.url, invitePath + ' Mac DMG');
      assert.equal(await apk.getAttribute('href'), android.path, invitePath + ' Android APK');
    }
    await page.goto(host+'?join=1');
    assert.equal(calls,1);
    items = [{label:null,code:first}];
    await page.goto(host);
    await page.waitForSelector('#reserved');
    assert.equal(await page.innerText('#invite-code'),first);
    // The user may sign out or switch Nosce accounts in another tab.
    await page.evaluate(() => {
      Object.defineProperty(document, 'hidden', {value:true, configurable:true});
      document.dispatchEvent(new Event('visibilitychange'));
    });
    assert.equal(await page.inputValue('#share-url'),'');
    assert.equal(await page.inputValue('#entry'),'');
    items = [{label:'Mac',code:second}];
    await page.evaluate(() => {
      delete document.hidden;
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await page.waitForSelector('#targets');
    assert.equal(await page.innerText('#invite-code'),second);
    items = [{label:'Mac',code:first}];
    let release;
    pending = new Promise(resolve => { release = resolve; });
    await page.goto(host);
    await page.fill('#entry',second);
    release();
    await page.click('#invite-form button[type=submit]');
    assert.equal(await page.innerText('#invite-code'),second);
    items = [];
    await page.goto(host);
    await page.waitForSelector('#entry');
    assert.equal(await page.inputValue('#entry'),'');
    assert(await page.isHidden('#share-card'));
    console.log('Passed six invite download pages, personal invites, device selection, guest priority, manual entry and anonymous use');
  } finally { await browser.close(); }
})().catch(error => { console.error(error); process.exitCode = 1; });
