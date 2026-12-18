// Chân dung vẽ ở độ phân giải cao, cùng bảng màu giữa ghế, phòng và tin nhắn.
const palettes = [
  ["#fff0d5", "#f7ae5a", "#9e452a"],
  ["#ddf7f0", "#55c4ae", "#1c5b6f"],
  ["#ffe2ef", "#ef93b5", "#903b65"],
  ["#e3ecff", "#7d9bf4", "#353574"],
  ["#eee7ff", "#b096fa", "#523993"],
  ["#fff5ce", "#fbd069", "#995d2c"],
  ["#ffe7de", "#f49879", "#8e4242"],
  ["#dcf5ff", "#61bbc9", "#23416b"],
  ["#e6f9d6", "#91ce67", "#327443"],
  ["#ffd9e0", "#fc737a", "#972f52"],
  ["#e4eafa", "#94b1ce", "#3b4e75"],
  ["#f9e0ff", "#ce82eb", "#73298e"],
] as const;

export function avatar(index: number) {
  const canvas = document.createElement("canvas");
  canvas.className = "avatar";
  canvas.width = canvas.height = 160;
  canvas.setAttribute("aria-hidden", "true");
  const c = canvas.getContext("2d");
  if (!c) return canvas;
  c.scale(2, 2);
  const [back, fur, shade] = palettes[index % palettes.length] ?? palettes[0];
  const ink = "#252242";
  const path = (fill: string, d: string) => {
    c.fillStyle = fill;
    c.fill(new Path2D(d));
  };
  const oval = (color: string, x: number, y: number, rx: number, ry: number) => {
    c.fillStyle = color;
    c.beginPath();
    c.ellipse(x, y, rx, ry, 0, 0, Math.PI * 2);
    c.fill();
  };
  oval(back, 40, 40, 40, 40);
  oval(shade, 40, 82, 26, 21);
  path("#fff", "M28 65H52L40 80Z");
  path(fur, "M14 38Q12 8 18 12L34 23H46L62 12Q68 8 66 38Z");
  path(shade, "M19 34 18 18 32 30ZM61 34 62 18 48 30Z");
  oval(fur, 40, 44, 29, 23);
  path(shade, "M33 22Q40 48 47 22Z");
  oval("#fff6e7", 40, 55, 13, 9);
  path(ink, "M35 51Q40 48 45 51L40 56Z");
  path(ink, "M30 56Q36 60 40 54Q44 60 50 56Q45 63 40 58Q35 63 30 56");
  for (const x of [28, 52]) {
    oval(ink, x, 43, 3.7, 5);
    oval("#fff", x - 1, 41, 1.3, 1.3);
    oval("#fc8e86", x === 28 ? 21 : 59, 51, 4, 2.4);
  }
  if (index % 3 === 1) {
    c.lineWidth = 2.5;
    c.strokeStyle = ink;
    c.stroke(new Path2D("M37 43Q40 41 43 43M37 43a9 9 0 1 1-18 0a9 9 0 1 1 18 0M61 43a9 9 0 1 1-18 0a9 9 0 1 1 18 0"));
  } else if (index % 3 === 0) {
    path(ink, "M25 23 30 9Q32 7 40 10L49 8 55 23Z");
    path(shade, "M26 18H54L56 25H24Z");
    oval(ink, 40, 25, 25, 4);
  } else {
    path(shade, "M28 72 29 63 40 68 51 63 52 72 40 69Z");
  }
  return canvas;
}
