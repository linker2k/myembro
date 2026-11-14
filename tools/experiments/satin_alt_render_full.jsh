// exp/satin-alt: full-size realistic PNG (16px/mm, px = (PES mm + 4) * 16) of saved PES files, like the v2 crops.
// usage: D=<dir with <id>-<mode>.pes> IDS=a,b MODES=ON jshell -R-Xmx6g -R-Djava.awt.headless=true --class-path <cp> tools/experiments/satin_alt_render_full.jsh
// Writes <id>-<mode>-full.png next to the PES; refuses to overwrite.
import io.github.linker2k.myembro.engine.render.realistic.*;
import io.github.linker2k.myembro.engine.io.*;
var D = System.getenv("D");
var ras = new RealisticThreadRendererTest().getRasterizer$engine_test();
for (var id : System.getenv("IDS").split(",")) for (var m : System.getenv("MODES").split(",")) {
  var out = new java.io.File(D + "/" + id + "-" + m + "-full.png");
  if (out.exists()) { System.out.println("exists " + out); continue; }
  var pat = PesReader.INSTANCE.read(java.nio.file.Files.readAllBytes(java.nio.file.Path.of(D + "/" + id + "-" + m + ".pes")));
  int mx = 0, my = 0; for (var s : pat.getStitches()) { mx = Math.max(mx, s.getX()); my = Math.max(my, s.getY()); }
  int w = (mx + 80) * 16 / 10, h = (my + 80) * 16 / 10;
  var segs = kotlin.sequences.SequencesKt.toList(PatternThreadSegments.INSTANCE.from(pat, -40.0, -40.0));
  var px = RealisticThreadRenderer.INSTANCE.render(w, h, FixedRealisticPreview.INSTANCE.getDpi(), segs, ras, null, FixedRealisticPreview.INSTANCE.getSvgScale());
  var img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB); img.setRGB(0, 0, w, h, px, 0, w);
  javax.imageio.ImageIO.write(img, "png", out); System.out.println(id + " " + m + " " + w + "x" + h);
}
/exit
