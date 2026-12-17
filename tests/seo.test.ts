import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { SITE_ORIGIN, canonicalPath, titleFor } from "../src/lib/seo";
import { LISTINGS } from "../src/market/universe";
import { parse } from "../src/router";

const paths = [...readFileSync("public/sitemap.xml", "utf8").matchAll(/<loc>([^<]+)<\/loc>/g)].map((match) => {
  assert.ok(match[1].startsWith(`${SITE_ORIGIN}/`), match[1]);
  return match[1].slice(SITE_ORIGIN.length);
});

test("사이트맵의 주소는 모두 색인되는 대표 주소다", () => {
  for (const path of paths) assert.equal(canonicalPath(parse(path)), path, path);
  assert.equal(new Set(paths).size, paths.length);
  assert.equal(new Set(paths.map((path) => titleFor(parse(path)))).size, paths.length, "화면 제목이 겹쳐요.");
});

test("상장 종목이 사이트맵에 모두 있다", () => {
  for (const { code } of LISTINGS) {
    assert.ok(paths.includes(`/market/${code}`), code);
    assert.ok(paths.includes(`/talk/${code}`), code);
  }
});

test("같은 화면은 한 주소로 모으고 로그인·없는 화면은 색인하지 않는다", () => {
  assert.equal(canonicalPath(parse("/trade/UMA")), "/market/UMA");
  assert.equal(canonicalPath(parse("/news/12")), "/news");
  for (const path of ["/mypage", "/admin/users", "/login", "/nope", "/market/NOPE", "/talk/NOPE"]) {
    assert.equal(canonicalPath(parse(path)), null, path);
  }
});

test("robots.txt가 사이트맵을 알린다", () => {
  assert.match(readFileSync("public/robots.txt", "utf8"), new RegExp(`^Sitemap: ${SITE_ORIGIN}/sitemap\\.xml$`, "m"));
});
