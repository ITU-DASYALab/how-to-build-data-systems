// Stamps a centred page number into the bottom margin of each PDF given as an argument.
// Chrome's --print-to-pdf cannot do this itself: page numbers need either the DevTools
// protocol or CSS margin boxes, and Chrome supports neither from the command line.
const fs = require('fs');
const { PDFDocument, StandardFonts, rgb } = require('pdf-lib');

const SIZE = 9;
const FROM_BOTTOM = 30; // points, inside the 20mm page margin

(async () => {
  for (const path of process.argv.slice(2)) {
    const pdf = await PDFDocument.load(fs.readFileSync(path));
    const font = await pdf.embedFont(StandardFonts.Helvetica);
    pdf.getPages().forEach((page, i) => {
      const label = String(i + 1);
      page.drawText(label, {
        x: (page.getWidth() - font.widthOfTextAtSize(label, SIZE)) / 2,
        y: FROM_BOTTOM,
        size: SIZE,
        font,
        color: rgb(0.4, 0.4, 0.4),
      });
    });
    fs.writeFileSync(path, await pdf.save());
  }
})();
