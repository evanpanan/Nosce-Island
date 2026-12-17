const assert = require('node:assert/strict');
const path = require('node:path');
const {chromium} = require('playwright');
const {headers} = require('../../vercel.json');
const site = 'https://island.nosce.xyz';
const main = 'https://www.nosce.xyz';
const cors = {'Access-Control-Allow-Origin':site,'Access-Control-Allow-Credentials':'true'};

(async () => {
  const browser = await chromium.launch({headless:true,executablePath:process.env.CHROMIUM_PATH||undefined});
  try {
    const page = await browser.newPage({locale:'zh-CN'});
    page.setDefaultTimeout(4000);
    let offline = false, invitations = 0;
    const state = name => page.waitForSelector('.site-account[data-session="'+name+'"]');
    await page.routeWebSocket('wss://api.hyperliquid.xyz/ws',()=>{});
    await page.context().route('**/*', async route => {
      const req = route.request(), url = new URL(req.url());
      if (url.origin === main) {
        if (url.pathname === '/api/island/watchlist') {
          assert.equal(await req.headerValue('cookie'),'nosce_user_session=fixture');
          return route.fulfill({headers:cors,json:{account:'a'.repeat(32),items:['hl:BTC']}});
        }
        if (url.pathname === '/api/island/invitations') {
          invitations++;
          return route.fulfill({headers:cors,json:{invitations:[]}});
        }
        assert.equal(req.url(),main+'/api/island/session');
        assert.equal(req.method(),'GET');
        assert.equal(await req.headerValue('origin'),site);
        assert.equal(await req.headerValue('referer'),null);
        if (offline) return route.abort();
        const authenticated = await req.headerValue('cookie') === 'nosce_user_session=fixture';
        return route.fulfill({headers:cors,json:{authenticated}});
      }
      if (url.origin !== site || url.pathname.startsWith('/api/')) return route.abort();
      const p = url.pathname;
      const file = path.join(__dirname,'../../public',p,p.endsWith('/')||p.endsWith('/invite')?'index.html':'');
      if (p.startsWith('/site-assets/')) return route.fulfill({path:file});
      const pattern = p.endsWith('/invite') ? ')/invite' : p.endsWith('/chart/') ? ')/chart/:path*' : ')/';
      const policy = headers.find(h=>h.source.endsWith(pattern)).headers.find(h=>h.key==='Content-Security-Policy');
      return route.fulfill({path:file,headers:{[policy.key]:policy.value}});
    });
    const focus = () => page.evaluate(()=>window.dispatchEvent(new Event('focus')));
    await page.goto(site+'/zh/');
    await state('guest');
    await page.context().addCookies([{name:'nosce_user_session',value:'fixture',url:main,secure:true,httpOnly:true,sameSite:'Lax'}]);
    await focus();
    await state('active');
    assert.equal(await page.evaluate(()=>document.cookie),'');
    await page.click('.site-account summary');
    assert.equal(await page.getAttribute('.account-panel a','href'),'/zh/invite');
    await page.keyboard.press('Escape');
    assert(await page.isHidden('.account-panel'));
    await page.click('.nav-chart');
    await state('active');
    assert.equal(invitations,0);
    const original = page.url();
    await page.click('.site-account summary');
    const [invite] = await Promise.all([page.waitForEvent('popup'), page.click('.account-panel a')]);
    await invite.waitForURL(site+'/zh/invite');
    assert.equal(await invite.evaluate(()=>window.opener),null);
    assert.equal(page.url(),original);
    await invite.close();
    await state('active');
    assert(await page.isHidden('.account-panel'));
    for (const route of ['chart/','','invite']) {
      for (const lang of ['zh','fr','en','es','ko']) {
        await page.goto(site+'/'+lang+'/'+route);
        await state('active');
        const invites = await page.locator('a[href$="/invite"]:not([hreflang])').evaluateAll(links =>
          links.map(a=>[a.pathname,a.target,a.relList.contains('noopener')]));
        assert(invites.length > 0);
        for (const link of invites) assert.deepEqual(link,['/'+lang+'/invite','_blank',true]);
        for (const width of [320,390,1024,1280]) {
          await page.setViewportSize({width,height:840});
          await page.click('.site-account summary');
          await page.waitForSelector('.account-panel');
          const layout = await page.evaluate(()=>{
            const rect = s => document.querySelector(s)?.getBoundingClientRect();
            return {
              avatar:rect('.site-account summary'),
              radius:getComputedStyle(document.querySelector('.site-account summary')).borderRadius,
              panel:rect('.account-panel'),
              angle:getComputedStyle(document.querySelector('.account-identity span')).transform,
              overflow:document.documentElement.scrollWidth - innerWidth,
              right:rect('.site-languages').right,
              chart:rect('.desk article'), assets:rect('.desk aside')
            };
          });
          assert.equal(layout.angle,'none');
          assert.equal(layout.radius,'50%');
          assert.equal(layout.avatar.width,40);
          assert.equal(layout.avatar.height,40);
          assert(layout.panel.left >= 0 && layout.panel.right <= width);
          await page.keyboard.press('Escape');
          assert(layout.right <= width + 1 && layout.overflow <= 1, JSON.stringify({lang,route,width,layout}));
          if (layout.chart) assert(width>1000 ? layout.chart.right <= layout.assets.left : layout.assets.bottom <= layout.chart.top);
        }
      }
    }
    await page.context().clearCookies();
    await focus();
    await state('guest');
    offline = true;
    await focus();
    await state('offline');
    offline = false;
    await page.click('.account-retry');
    await state('guest');
    console.log('Session, logout, failure recovery and responsive asset placement passed in all languages');
  } finally { await browser.close(); }
})().catch(error=>{console.error(error);process.exitCode=1});
