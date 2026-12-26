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
  const routes=['index','batch','datasets','history','insights','monitor','costs','account'];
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
  assert.deepEqual(errors,[]);
}
run().catch(e=>{console.error(e.message);process.exitCode=1}).finally(async()=>browser?.close());
