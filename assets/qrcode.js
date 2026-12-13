/* ArtFrame TV — Minimal ISO/IEC 18004 QR Code Generator (Byte mode, ECC-M, Versions 1..6, zero deps) */
(function () {
  'use strict';

  // Version 1..6 ECC-M tables: [totalCodewords, ecPerBlock, numBlocks, alignCenter]
  const VER = [
    null,
    [26,  10, 1, 0],   // V1: 21x21, 16 data bytes (14 chars)
    [44,  16, 1, 18],  // V2: 25x25, 28 data bytes (26 chars)
    [70,  26, 1, 22],  // V3: 29x29, 44 data bytes (42 chars)
    [100, 18, 2, 26],  // V4: 33x33, 64 data bytes (62 chars)
    [134, 24, 2, 30],  // V5: 37x37, 86 data bytes (84 chars)
    [172, 16, 4, 34],  // V6: 41x41, 108 data bytes (106 chars)
  ];

  // GF(256) multiply with primitive poly 0x11D
  function gfMul(x, y) {
    let z = 0;
    for (let i = 7; i >= 0; i--) {
      z = (z << 1) ^ ((z >>> 7) * 0x11D);
      z ^= ((y >>> i) & 1) * x;
    }
    return z;
  }

  function rsGenPoly(deg) {
    let poly = new Uint8Array(deg);
    poly[deg - 1] = 1;
    let root = 1;
    for (let i = 0; i < deg; i++) {
      for (let j = 0; j < deg; j++) {
        poly[j] = gfMul(poly[j], root);
        if (j + 1 < deg) poly[j] ^= poly[j + 1];
      }
      root = gfMul(root, 2);
    }
    return poly;
  }

  function rsRemainder(data, ecLen) {
    const gen = rsGenPoly(ecLen);
    const rem = new Uint8Array(ecLen);
    for (let i = 0; i < data.length; i++) {
      const factor = data[i] ^ rem[0];
      for (let j = 0; j < ecLen - 1; j++) rem[j] = rem[j + 1];
      rem[ecLen - 1] = 0;
      for (let j = 0; j < ecLen; j++) rem[j] ^= gfMul(gen[j], factor);
    }
    return rem;
  }

  function encodeQr(text) {
    // UTF-8 bytes
    const bytes = [];
    for (let i = 0; i < text.length; i++) {
      let c = text.charCodeAt(i);
      if (c < 0x80) bytes.push(c);
      else if (c < 0x800) { bytes.push(0xC0 | (c >> 6), 0x80 | (c & 63)); }
      else { bytes.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63)); }
    }

    let ver = 1;
    for (; ver <= 6; ver++) {
      const cap = VER[ver][0] - VER[ver][1] * VER[ver][2];
      if (bytes.length + 2 <= cap) break;
    }
    if (ver > 6) ver = 6;

    const [totalCw, ecPerBlk, numBlks, alignC] = VER[ver];
    const dataCap = totalCw - ecPerBlk * numBlks;
    const size = ver * 4 + 17;

    // Build bit stream: Byte mode (0100) + 8-bit length + payload + terminator + padding
    const bits = [];
    function pushBits(val, len) {
      for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1);
    }
    pushBits(0b0100, 4);
    pushBits(bytes.length, 8);
    for (let i = 0; i < bytes.length; i++) pushBits(bytes[i], 8);
    pushBits(0, Math.min(4, dataCap * 8 - bits.length));
    while (bits.length % 8 !== 0) bits.push(0);

    const dataCw = new Uint8Array(dataCap);
    for (let i = 0; i < bits.length / 8; i++) {
      let b = 0;
      for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j];
      dataCw[i] = b;
    }
    for (let i = bits.length / 8, pad = 0; i < dataCap; i++, pad ^= 1) {
      dataCw[i] = pad ? 0x11 : 0xEC;
    }

    // Split into RS blocks and interleave
    const blkDataLen = Math.floor(dataCap / numBlks);
    const blocks = [];
    const ecs = [];
    for (let b = 0; b < numBlks; b++) {
      const slice = dataCw.subarray(b * blkDataLen, (b + 1) * blkDataLen);
      blocks.push(slice);
      ecs.push(rsRemainder(slice, ecPerBlk));
    }

    const codewords = [];
    for (let i = 0; i < blkDataLen; i++) {
      for (let b = 0; b < numBlks; b++) codewords.push(blocks[b][i]);
    }
    for (let i = 0; i < ecPerBlk; i++) {
      for (let b = 0; b < numBlks; b++) codewords.push(ecs[b][i]);
    }

    // Matrix & function-module map
    const mat = Array.from({ length: size }, () => new Int8Array(size));
    const isFunc = Array.from({ length: size }, () => new Uint8Array(size));

    function setFunc(x, y, dark) {
      if (x < 0 || y < 0 || x >= size || y >= size) return;
      mat[y][x] = dark ? 1 : 0;
      isFunc[y][x] = 1;
    }

    // Timing patterns
    for (let i = 0; i < size; i++) {
      setFunc(6, i, (i & 1) === 0);
      setFunc(i, 6, (i & 1) === 0);
    }

    // 3 Finder patterns + separators
    function drawFinder(cx, cy) {
      for (let dy = -4; dy <= 4; dy++) {
        for (let dx = -4; dx <= 4; dx++) {
          const dist = Math.max(Math.abs(dx), Math.abs(dy));
          setFunc(cx + dx, cy + dy, dist !== 2 && dist !== 4);
        }
      }
    }
    drawFinder(3, 3);
    drawFinder(size - 4, 3);
    drawFinder(3, size - 4);

    // Alignment pattern (Versions 2..6)
    if (alignC > 0) {
      for (let dy = -2; dy <= 2; dy++) {
        for (let dx = -2; dx <= 2; dx++) {
          setFunc(alignC + dx, alignC + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
        }
      }
    }

    // Reserve format info areas & dark module
    for (let i = 0; i <= 8; i++) {
      if (i !== 6) { setFunc(8, i, false); setFunc(i, 8, false); }
    }
    for (let i = 0; i < 8; i++) setFunc(size - 1 - i, 8, false);
    for (let i = 0; i < 7; i++) setFunc(8, size - 1 - i, false);
    setFunc(8, size - 8, true); // Dark module

    // Place data bits in zigzag columns
    let bitIdx = 0;
    const totalBits = codewords.length * 8;
    for (let right = size - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      for (let vert = 0; vert < size; vert++) {
        const y = ((right + 1) & 2) === 0 ? (size - 1 - vert) : vert;
        for (let j = 0; j < 2; j++) {
          const x = right - j;
          if (!isFunc[y][x]) {
            let dark = 0;
            if (bitIdx < totalBits) {
              dark = (codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1;
              bitIdx++;
            }
            mat[y][x] = dark;
          }
        }
      }
    }

    // Format info BCH (ECC-M = format indicator 0b00)
    function drawFormat(mask) {
      const data = (0b00 << 3) | mask;
      let rem = data;
      for (let i = 0; i < 10; i++) rem = (rem << 1) ^ ((rem >>> 9) * 0x537);
      const fmt = ((data << 10) | rem) ^ 0x5412;
      for (let i = 0; i <= 5; i++) setFunc(8, i, ((fmt >>> i) & 1) !== 0);
      setFunc(8, 7, ((fmt >>> 6) & 1) !== 0);
      setFunc(8, 8, ((fmt >>> 7) & 1) !== 0);
      setFunc(7, 8, ((fmt >>> 8) & 1) !== 0);
      for (let i = 9; i < 15; i++) setFunc(14 - i, 8, ((fmt >>> i) & 1) !== 0);
      for (let i = 0; i < 8; i++) setFunc(size - 1 - i, 8, ((fmt >>> i) & 1) !== 0);
      for (let i = 8; i < 15; i++) setFunc(8, size - 15 + i, ((fmt >>> i) & 1) !== 0);
      setFunc(8, size - 8, true);
    }

    function applyMask(mask) {
      for (let y = 0; y < size; y++) {
        for (let x = 0; x < size; x++) {
          if (isFunc[y][x]) continue;
          let inv = false;
          switch (mask) {
            case 0: inv = ((x + y) % 2) === 0; break;
            case 1: inv = (y % 2) === 0; break;
            case 2: inv = (x % 3) === 0; break;
            case 3: inv = ((x + y) % 3) === 0; break;
            case 4: inv = ((Math.floor(y / 2) + Math.floor(x / 3)) % 2) === 0; break;
            case 5: inv = ((x * y) % 2 + (x * y) % 3) === 0; break;
            case 6: inv = (((x * y) % 2 + (x * y) % 3) % 2) === 0; break;
            case 7: inv = (((x + y) % 2 + (x * y) % 3) % 2) === 0; break;
          }
          if (inv) mat[y][x] ^= 1;
        }
      }
    }

    // Pick lowest-penalty mask (N1 runs + N2 2x2 blocks + balance)
    let bestMask = 0, bestScore = 1e9;
    for (let m = 0; m < 8; m++) {
      applyMask(m);
      drawFormat(m);
      let score = 0, darkCount = 0;
      for (let y = 0; y < size; y++) {
        let run = 1;
        for (let x = 0; x < size; x++) {
          darkCount += mat[y][x];
          if (x > 0) {
            if (mat[y][x] === mat[y][x - 1]) { run++; if (run === 5) score += 3; else if (run > 5) score += 1; }
            else run = 1;
          }
          if (y > 0 && x > 0) {
            const c = mat[y][x];
            if (c === mat[y][x - 1] && c === mat[y - 1][x] && c === mat[y - 1][x - 1]) score += 3;
          }
        }
      }
      for (let x = 0; x < size; x++) {
        let run = 1;
        for (let y = 1; y < size; y++) {
          if (mat[y][x] === mat[y - 1][x]) { run++; if (run === 5) score += 3; else if (run > 5) score += 1; }
          else run = 1;
        }
      }
      const k = Math.abs(darkCount * 20 - size * size * 10);
      score += Math.floor(k / (size * size)) * 10;
      if (score < bestScore) { bestScore = score; bestMask = m; }
      applyMask(m); // revert
    }
    applyMask(bestMask);
    drawFormat(bestMask);
    return { size, mat };
  }

  function renderToSvg(text, px) {
    const qr = encodeQr(text);
    const pad = 3;
    const total = qr.size + pad * 2;
    let d = '';
    for (let y = 0; y < qr.size; y++) {
      for (let x = 0; x < qr.size; x++) {
        if (qr.mat[y][x]) d += 'M' + (x + pad) + ',' + (y + pad) + 'h1v1h-1z';
      }
    }
    const dim = px || 220;
    return '<svg xmlns="http://www.w3.org/2000/svg" width="' + dim + '" height="' + dim + '" viewBox="0 0 ' + total + ' ' + total + '" shape-rendering="crispEdges">' +
      '<rect width="' + total + '" height="' + total + '" fill="#ffffff"/>' +
      '<path d="' + d + '" fill="#0b0d12"/>' +
      '</svg>';
  }

  window.ArtQR = { encode: encodeQr, toSvg: renderToSvg };
})();
