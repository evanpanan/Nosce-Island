// Run on macOS with Playwright and Chromium installed. No network assets.
const {chromium} = require('playwright');
const {readFileSync, writeFileSync, mkdtempSync} = require('node:fs');
const {execFileSync} = require('node:child_process');
const {deflateSync, crc32} = require('node:zlib');
const {tmpdir} = require('node:os');
const {join} = require('node:path');
process.chdir(join(__dirname, '..'));
const read = name => readFileSync('Brand/Nosce-Wave'+name+'.svg','utf8');
const mark = read('-Mark');
const frame = read('-Sky');
const face = frame.replace('</svg>',mark+'</svg>');
writeFileSync('Brand/Nosce-Wave.svg',face);
const svg = (body, view='0 0 1024 1024') =>
  '<svg xmlns="http://www.w3.org/2000/svg" viewBox="'+view+'">'+body+'</svg>';
const tile = (size,r) => svg(`
  <defs><clipPath id="tile"><rect width="1024" height="1024" rx="${r}"/></clipPath></defs>
  <g transform="translate(${(1024-size)/2} ${(1024-size)/2}) scale(${size/1024})">
    <g clip-path="url(#tile)">${face}</g>
    <rect x="4" y="4" width="1016" height="1016" rx="${r-4}" fill="none" stroke="#A5FFE7" stroke-width="8" opacity=".19"/>
  </g>`);
const web = tile(1024,246);
writeFileSync('Server/nosce/public/mark.svg', web.replace(/ +$/gm,'')+'\n');

// Apple requires RGB without an alpha channel, including when all pixels are opaque.
function rgbPNG(raw, size) {
  const word = n => { const b=Buffer.alloc(4); b.writeUInt32BE(n); return b; };
  const chunk = (tag, bytes) => {
    const content = Buffer.concat([Buffer.from(tag),bytes]);
    return Buffer.concat([word(bytes.length),content,word(crc32(content))]);
  };
  return Buffer.concat([Buffer.from('89504e470d0a1a0a','hex'),
    chunk('IHDR', Buffer.concat([word(size),word(size),Buffer.from([8,2,0,0,0])])),
    chunk('IDAT',deflateSync(raw)),chunk('IEND',Buffer.alloc(0))]);
}
async function build(){
  const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH});
  try {
    const page = await browser.newPage();
    async function render(file, source, size=1024, opaque=false) {
      const data = await page.evaluate(async ({source,size,opaque})=>{
        const image = new Image();
        image.src='data:image/svg+xml;charset=utf-8,'+encodeURIComponent(source);
        await image.decode();
        const canvas=document.createElement('canvas');
        canvas.width=canvas.height=size;
        const ctx=canvas.getContext('2d');
        ctx.drawImage(image,0,0,size,size);
        if (!opaque) return canvas.toDataURL().split(',')[1];
        const pixels=ctx.getImageData(0,0,size,size).data;
        let raw='';
        for(let i=0;i<pixels.length;i+=4){
          if(pixels[i+3]!==255) throw Error('Unexpected alpha');
          if(i%(4*size)===0) raw+='\0';
          raw+=String.fromCharCode(pixels[i],pixels[i+1],pixels[i+2]);
        }
        return btoa(raw);
      }, {source,size,opaque});
      const bytes=Buffer.from(data,'base64');
      writeFileSync(file,opaque?rgbPNG(bytes,size):bytes);
    }
    await render('App/Assets.xcassets/AppIcon.appiconset/AppIcon.png',face,1024,true);
    await render('Server/nosce/public/island-touch.png',face,180,true);
    await render('Mac/Assets.xcassets/MacAppIcon.appiconset/icon-1024.png',tile(832,212));
    await render('Shared/Brand.xcassets/WaveMark.imageset/WaveMark.png',mark,192);
    // The launcher masks a 72dp window of its 108dp adaptive layers.
    const folder='Android/res/drawable-nodpi/island_launcher_';
    await render(folder+'sky.png',frame.replace(/<path /g, '<path transform="translate(0 42) scale(1 .81)" '),432);
    await render(folder+'wave.png',svg('<g transform="translate(184 184) scale(.64)">'+mark+'</g>'),432);
    const disk=svg(`<rect x="94" y="202" width="836" height="660" rx="138" fill="#081922"/>
      <clipPath id="disk"><rect x="94" y="176" width="836" height="540" rx="134"/></clipPath>
      <g clip-path="url(#disk)">
        <g transform="translate(94 176) scale(.817 .53)">${frame}</g>
        <g transform="translate(198 132) scale(.61)">${mark}</g>
      </g>
      <rect x="710" y="771" width="80" height="20" rx="10" fill="#65F2CA"/>`);
    const icons=mkdtempSync(join(tmpdir(),'nosce-'))+'/Installer.iconset';
    require('node:fs').mkdirSync(icons);
    for (const size of [16,32,128,256,512]) {
      await render(icons+'/icon_'+size+'x'+size+'.png',disk,size);
      await render(icons+'/icon_'+size+'x'+size+'@2x.png',disk,size*2);
    }
    execFileSync('iconutil',['-c','icns',icons,'-o','Brand/Nosce-Mac-Installer.icns']);
  } finally { await browser.close(); }
}
build().catch(e=>{console.error(e);process.exitCode=1});
