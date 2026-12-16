// Chân dung 16 × 16 vẽ từ các ô màu, dùng lại theo ghế trên mọi kích thước màn hình.
const palettes = [
  ["#ffc670", "#c06b48", "#573956"],
  ["#8de2c0", "#409597", "#2a475c"],
  ["#ef96ad", "#b94b7e", "#53304e"],
  ["#a3c9ff", "#607ac6", "#333461"],
  ["#caadff", "#8155ce", "#402b6c"],
  ["#ffe87c", "#db9240", "#563e57"],
  ["#ffa58d", "#d35a59", "#6f2c53"],
  ["#70d0df", "#4597c1", "#2b355a"],
] as const;
export function avatar(index: number) {
  const canvas = document.createElement("canvas");
  canvas.className = "avatar";
  canvas.width = canvas.height = 16;
  canvas.setAttribute("aria-hidden", "true");
  const c = canvas.getContext("2d");
  if (!c) return canvas;
  const [coat, shade, back] = palettes[index % palettes.length] ?? palettes[0];
  const ink = "#161326",
    light = "#fff1cf";
  function box(x: number, y: number, w: number, h: number, color: string) {
    if (!c) return;
    c.fillStyle = color;
    c.fillRect(x, y, w, h);
  }
  box(0, 0, 16, 16, back);
  box(1, 1, 1, 1, coat);
  box(14, 4, 1, 1, coat);
  box(2, 14, 12, 2, ink);
  box(4, 13, 8, 3, shade);
  for (const x of [2, 10]) {
    if (index % 4 === 0) {
      box(x, 2, 4, 5, ink);
      box(x + 1, 3, 2, 4, coat);
      box(x + 1, 4, 2, 3, "#f9968d");
    } else if (index % 4 === 1) {
      box(x + 1, 0, 3, 6, ink);
      box(x + 2, 1, 1, 5, coat);
    } else if (index % 4 === 2) {
      box(x - 1, 3, 6, 5, ink);
      box(x, 4, 4, 4, shade);
    }
  }
  box(3, 4, 10, 10, ink);
  box(2, 6, 12, 6, ink);
  box(3, 6, 10, 6, shade);
  box(4, 5, 8, 8, shade);
  box(3, 6, 10, 5, coat);
  box(4, 5, 8, 7, coat);
  box(5, 10, 6, 3, light);
  box(7, 10, 2, 1, ink);
  box(7, 11, 1, 1, shade);
  for (const x of [5, 10]) {
    if (index % 4 === 2) box(x - 1, 7, 3, 3, back);
    box(x, 7, 1, 3, ink);
    box(x, 7, 1, 1, light);
    box(x === 5 ? 3 : 11, 10, 2, 1, "#f59283");
  }
  if (index % 4 === 3) {
    box(4, 2, 8, 4, ink);
    box(2, 5, 12, 1, ink);
    box(5, 3, 6, 1, shade);
    box(4, 4, 8, 1, "#ffc670");
  }
  if (index >= 4) {
    box(3, 7, 10, 1, ink);
    box(4, 8, 3, 2, ink);
    box(9, 8, 3, 2, ink);
    box(4, 8, 1, 1, light);
    box(9, 8, 1, 1, light);
  }
  box(6, 14, 4, 1, light);
  box(7, 14, 2, 2, coat);
  return canvas;
}

export function snow() {
  const sky = document.createElement("div");
  sky.className = "snow";
  sky.setAttribute("aria-hidden", "true");
  for (let i = 0; i < 32; i++) {
    const star = document.createElement("i");
    star.style.left = `${(i * 31.17) % 100}%`;
    star.style.animationDuration = `${12 + ((i * 7) % 16)}s`;
    star.style.animationDelay = `-${(i * 11.34) % 25}s`;
    sky.append(star);
  }
  document.body.prepend(sky);
}
