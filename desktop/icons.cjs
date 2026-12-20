// Render the repository's artwork to native application icon formats.
const fs=require('node:fs'), cp=require('node:child_process');
const {Resvg}=require('@resvg/resvg-js');
const svg=fs.readFileSync(process.argv[2]);
const png=width=>Buffer.from(new Resvg(svg,{fitTo:{mode:'width',value:width}}).render().asPng());
if (process.platform==='darwin') {
  fs.mkdirSync('desktop.iconset',{recursive:true});
  for(const size of [16,32,128,256,512])for(const scale of [1,2])
    fs.writeFileSync('desktop.iconset/icon_'+size+'x'+size+(scale===2?'@2x':'')+'.png',png(size*scale));
  cp.execFileSync('iconutil',['-c','icns','desktop.iconset','-o','desktop.icns']);
} else {
  const sizes=[16,24,32,48,64,128,256], list=sizes.map(png);
  const h=Buffer.alloc(6+list.length*16);h.writeUInt16LE(1,2);h.writeUInt16LE(list.length,4);
  let offset=h.length;
  list.forEach((b,i)=>{const j=6+16*i;h[j]=h[j+1]=sizes[i]%256;h.writeUInt16LE(1,j+4);h.writeUInt16LE(32,j+6);h.writeUInt32LE(b.length,j+8);h.writeUInt32LE(offset,j+12);offset+=b.length});
  fs.writeFileSync('desktop.ico',Buffer.concat([h,...list]));
}
