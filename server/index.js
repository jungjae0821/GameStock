import { createServer } from "node:http";
import { createReadStream } from "node:fs";
import { stat, realpath } from "node:fs/promises";
import { extname, join, normalize, resolve, relative, isAbsolute, sep } from "node:path";
import { fileURLToPath } from "node:url";

const distDir = resolve(fileURLToPath(new URL("../dist", import.meta.url)));
const port = Number(process.env.PORT ?? 4173);

const mimeTypes = {
  ".css": "text/css; charset=utf-8",
  ".html": "text/html; charset=utf-8",
  ".ico": "image/x-icon",
  ".js": "text/javascript; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".map": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".txt": "text/plain; charset=utf-8",
  ".xml": "application/xml; charset=utf-8",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
};

const immutable = /-[A-Za-z0-9_]{8,}\./;

const inside = (root, path) => {
  const suffix = relative(root, path);
  return suffix !== ".." && !suffix.startsWith(`..${sep}`) && !isAbsolute(suffix);
};

async function resolveFile(root, pathname) {
  const candidate = normalize(join(root, decodeURIComponent(pathname)));
  if (!inside(root, candidate)) return null;
  try {
    const [actualRoot, actualFile] = await Promise.all([realpath(root), realpath(candidate)]);
    if (!inside(actualRoot, actualFile)) return null;
    const info = await stat(actualFile);
    if (!info.isFile()) return null;
    return { path: actualFile, size: info.size };
  } catch {
    return null;
  }
}

function send(res, status, headers, body) {
  res.writeHead(status, headers);
  if (body === null || body === undefined) {
    res.end();
    return;
  }
  if (typeof body === "string" || Buffer.isBuffer(body)) {
    res.end(body);
    return;
  }
  /* 파일은 스트림으로 흘려보낸다. res.end(stream)은 거부된다. */
  body.on("error", () => res.destroy());
  body.pipe(res);
}

export function createStaticServer(root = distDir) {
  root = resolve(root);
  return createServer(async (req, res) => {
  try {
  const url = new URL(req.url ?? "/", "http://localhost");
  if (req.method !== "GET" && req.method !== "HEAD") {
    send(res, 405, { allow: "GET, HEAD" });
    return;
  }
  if (url.pathname === "/healthz") {
    send(res, 200, { "content-type": "text/plain; charset=utf-8" }, "ok");
    return;
  }

  const asset = await resolveFile(root, url.pathname);
  if (asset) {
    const type = mimeTypes[extname(asset.path)] ?? "application/octet-stream";
    const cache = immutable.test(asset.path)
      ? "public, max-age=31536000, immutable"
      : "public, max-age=300";
    send(
      res,
      200,
      { "content-type": type, "content-length": asset.size, "cache-control": cache },
      req.method === "HEAD" ? null : createReadStream(asset.path),
    );
    return;
  }

  const fallback = await resolveFile(root, "/index.html");
  if (!fallback) {
    send(res, 503, { "content-type": "text/plain; charset=utf-8" }, "dist/ not found. Run npm run build.");
    return;
  }
  send(
    res,
    200,
    { "content-type": "text/html; charset=utf-8", "cache-control": "no-cache" },
    req.method === "HEAD" ? null : createReadStream(fallback.path),
  );
  } catch (error) {
    if (res.headersSent) { res.destroy(); return; }
    send(res, error instanceof URIError || error instanceof TypeError ? 400 : 500,
      { "content-type": "text/plain; charset=utf-8", "cache-control": "no-store" }, "Invalid request");
  }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
createStaticServer().listen(port, "0.0.0.0", () => {
  console.log(`씹덕주식 프론트엔드: http://0.0.0.0:${port} (dist: ${distDir})`);
});
}
