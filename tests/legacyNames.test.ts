import test from "node:test";
import assert from "node:assert/strict";
import { migrateLegacyStorage } from "../src/lib/legacyNames";

function memoryStorage(initial: Record<string, string>): Storage {
  const data = new Map(Object.entries(initial));
  return {
    get length() { return data.size; },
    key: (index: number) => [...data.keys()][index] ?? null,
    getItem: (key: string) => data.get(key) ?? null,
    setItem: (key: string, value: string) => { data.set(key, value); },
    removeItem: (key: string) => { data.delete(key); },
    clear: () => data.clear(),
  };
}

test("옛 gamestock 저장 키를 같은 구분자의 syuen 키로 옮긴다", () => {
  const storage = memoryStorage({
    "gamestock.indicators": "[\"ma\"]",
    "gamestock-site-notice-seen": "1,2",
    "gamestock:public-market": "{}",
    "gamestock-mentor:uid1": "{\"step\":3}",
    "shuen.theme": "light",
  });
  migrateLegacyStorage(storage);
  assert.equal(storage.getItem("syuen.indicators"), "[\"ma\"]");
  assert.equal(storage.getItem("syuen-site-notice-seen"), "1,2");
  assert.equal(storage.getItem("syuen:public-market"), "{}");
  assert.equal(storage.getItem("syuen-mentor:uid1"), "{\"step\":3}");
  assert.equal(storage.getItem("shuen.theme"), "light");
  assert.equal(storage.getItem("gamestock.indicators"), null);
});

test("새 키에 값이 이미 있으면 새 값을 남긴다", () => {
  const storage = memoryStorage({ "gamestock-ranking-tab": "fandom", "syuen-ranking-tab": "weekly" });
  migrateLegacyStorage(storage);
  assert.equal(storage.getItem("syuen-ranking-tab"), "weekly");
  assert.equal(storage.getItem("gamestock-ranking-tab"), null);
});

test("예전 앱이 직접 읽는 로그아웃 표시는 옮기지 않는다", () => {
  const storage = memoryStorage({ "gamestock-native-signout": "1" });
  migrateLegacyStorage(storage);
  assert.equal(storage.getItem("gamestock-native-signout"), "1");
});
