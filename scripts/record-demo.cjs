'use strict';
// Optional documentation tool. Requires Playwright with Chromium or Edge, and sharp.
const {chromium}=require('playwright');
const sharp=require('sharp');
const assert=require('node:assert/strict');
const base='http://127.0.0.1:18091';
let browser;
async function record(){
  browser=await chromium.launch({channel:process.env.PLAYWRIGHT_CHANNEL||undefined,headless:true});
  const page=await browser.newPage({viewport:{width:1380,height:950}});
  const errors=[],frames=[];
  page.on('pageerror',e=>errors.push(e.message));
  async function capture(selector){
    await page.waitForSelector(selector);
    await page.waitForTimeout(350);
    const buf=await page.screenshot({animations:'disabled'});
    frames.push(await sharp(buf).resize(1104).png().toBuffer());
  }
  await page.goto(base+'/account.html');
  await page.fill('#username','admin');
  await page.fill('#password',process.env.RAGDIFF_TEST_ADMIN_PASSWORD);
  await page.click('#sign button');
  await page.waitForSelector('#shortcuts');
  await page.click('#shortcuts a[href="/"]');
  await capture('main:not([hidden])');
  await page.goto(base+'/batch.html');
  await page.click('#demo');
  await page.click('#start');
  await capture('#complete:not([hidden])');
  await page.click('#insights');
  await capture('.stage');
  await page.click('[data-group=C1]');
  await page.click('[data-sample="1"]');
  await page.locator('.trace').scrollIntoViewIfNeeded();
  await page.evaluate(()=>window.scrollTo(0,document.body.scrollHeight));
  await capture('#timeline');
  await page.click('#report');
  await capture('#plans .action');
  await page.goto(base+'/monitor.html');
  await page.click('#preview');
  await capture('#output .result');
  assert.deepEqual(errors,[]);
  const animation=await sharp(frames,{join:{animated:true}}).gif({delay:[3000,3000,3700,3800,4000,3700],loop:0,effort:5}).toBuffer();
  const info=await sharp(animation,{animated:true}).metadata();
  assert.equal(info.pages,frames.length);
  require('node:fs').writeFileSync('docs/demo.gif',animation);
  console.log('Demo pages',info.pages,'bytes',animation.length);
}
record().catch(e=>{console.error(e.message);process.exitCode=1}).finally(async()=>{if(browser)await browser.close()});
