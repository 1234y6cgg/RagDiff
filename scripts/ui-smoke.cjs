'use strict';
// Local UI regression test. Run against a single-user instance with demo data.
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const port=Number(process.env.RAGDIFF_UI_PORT || 8080);
const base='http://127.0.0.1:'+port;
const out='reports/ui';
let browser;
async function run(){
  fs.mkdirSync(out,{recursive:true});
  browser=await chromium.launch({channel:process.env.PLAYWRIGHT_CHANNEL||undefined,headless:true});
  const page=await browser.newPage();
  const errors=[];
  page.setDefaultTimeout(8000);
  page.on('pageerror',e=>errors.push(e.message));
  const routes=['index','lab','batch','datasets','history','insights','monitor','costs','account'];
  for(const width of [1440,390,1024,1152,768,360]){
    await page.setViewportSize({width,height:width<700?844:940});
    for(const route of routes){
      await page.goto(base+'/'+route+'.html',{waitUntil:'networkidle'});
      if(route!=='account') {
        assert.equal(await page.locator('.rail [aria-current=page]').count(),1);
        assert.equal(await page.locator('.railTrigger').isVisible(),width<=1100);
      }
      if(route==='index')await page.waitForSelector('#matrix button');
      if([1440,390].includes(width))await page.screenshot({path:out+'/'+route+width+'.png'});
      const overflow=await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth);
      if(overflow>1)errors.push(route+' @ '+width+' overflow '+overflow);
      if(route==='lab'){
        await page.waitForSelector('#answers .reply');
        assert.match(await page.locator('#answers .reply').last().textContent(),/30 天/);
        await page.click('#run');
        await page.waitForSelector('#cases details');
        assert.equal(await page.locator('#cases details').count(),7);
        await page.locator('#cases summary').first().click();
        await page.waitForSelector('#cases .reply');
        if(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth)>1)errors.push('lab results @ '+width);
        if(width===1440){
          const [download]=await Promise.all([page.waitForEvent('download'),page.locator('#files button').first().click()]);
          const snapshot=JSON.parse(fs.readFileSync(await download.path(),'utf8'));
          assert.equal(snapshot.lab.version,1);
          assert.equal(snapshot.paired,7);
          await page.fill('#question','支持哪些加密货币支付？');
          await page.click('#preview');
          await page.getByText('证据不足，已拒答',{exact:true}).first().waitFor();
        }
      }
      if(route!=='index') continue;
      if(width<=1100){
        await page.click('.railTrigger');
        await page.waitForSelector('.rail [aria-current]');
        await page.keyboard.press('Escape');
        assert.equal(await page.locator('.rail').isVisible(),false);
      }
      await page.click('#gate');
      await page.waitForSelector('dialog[open]');
      await page.keyboard.press('Escape');
      await page.click('#matrix button');
      await page.waitForSelector('dialog[open]');
      await page.keyboard.press('Escape');
      await page.click('[data-state="down"]');
      assert.equal(await page.inputValue('#state'),'退化');
      assert.equal(await page.textContent('#count'),await page.textContent('[data-state=down] b'));
      await page.click('#resetFilters');
      assert.equal(await page.textContent('#count'),'18');
      await page.fill('#query','Q02');
      assert.equal(await page.textContent('#count'),'1');
      await page.click('#resetFilters');
      await page.fill('#k','2');
      await page.click('#cutoff button');
      await page.getByText('Recall@2',{exact:true}).first().waitFor();
      await page.click('#judgeDemo');
      await page.waitForSelector('#judgeStats button');
    }
    console.log('Checked width',width,errors);
  }
  // Check the real multipart import path and preview a private draft without publishing it.
  await page.setViewportSize({width:1280,height:900});
  await page.goto(base+'/datasets.html',{waitUntil:'networkidle'});
  await page.click('#create');
  await page.fill('#name','实验室导入验证');
  await page.click('#submit');
  await page.click('#upload');
  await page.setInputFiles('#file',{name:'guide.md',mimeType:'text/markdown',buffer:Buffer.from('测试套餐的日志保留 15 天。')});
  await page.click('#submit');
  await page.click('#openLab');
  await page.waitForSelector('#notice:not(:empty)');
  assert.equal(await page.isDisabled('#run'),true);
  await page.fill('#question','测试套餐的日志保留多久？');
  await page.click('#preview');
  await page.waitForSelector('#answers .reply');
  assert.match(await page.locator('#answers .reply').first().textContent(),/15 天/);
  console.log('Checked draft document upload and retrieval');
  assert.deepEqual(errors,[]);
}
run().catch(e=>{console.error(e.message);process.exitCode=1}).finally(async()=>browser?.close());
