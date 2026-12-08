import { expect, test } from "@playwright/test";
import { MockBackend, signIn, TEST_USER } from "./mockBackend";

/* 슈엔 튜토리얼: 처음 온 사람에게 먼저 말을 걸고, OJT를 한 단계씩 그 화면으로 데려간다. */

// 대사를 한 글자씩 찍지 않고 바로 다 보여 주게 해서, "다음" 한 번이 한 장이 되게 한다.
test.use({ contextOptions: { reducedMotion: "reduce" } });

test("처음 온 사람에게는 로그인 전에 슈엔이 먼저 첫 출근 안내를 띄운다", async ({ page }) => {
  await MockBackend.install(page, { welcome: true });
  await page.goto("/market");
  const dialog = page.getByRole("dialog", { name: "첫 출근" });
  await expect(dialog).toBeVisible();
  for (let index = 0; index < 3; index += 1) await dialog.getByRole("button", { name: "다음" }).click();
  await expect(dialog.getByRole("button", { name: "체험으로 바로 시작" })).toBeVisible();
  await dialog.getByRole("button", { name: "로그인할게요" }).click();
  await expect(dialog).toBeHidden();

  // 한 번 인사한 브라우저에서는 다시 띄우지 않는다.
  await page.goto("/market");
  await page.waitForTimeout(1500);
  await expect(page.getByRole("dialog", { name: "첫 출근" })).toHaveCount(0);
});

test("OJT 카드의 이어서는 지금 단계의 화면으로 가고, 끝내면 다음 단계를 안내한다", async ({ page, isMobile }) => {
  test.skip(isMobile, "데스크톱 흐름만 본다");
  const backend = await MockBackend.install(page);
  backend.career = { fandomCode: "GI", done: new Set(["FANDOM"]) };
  // 첫 출근 대사는 이미 본 사람으로 시작한다. 지금 단계는 종목 화면 보기.
  await page.addInitScript((uid) => {
    window.localStorage.setItem(`syuen-mentor:${uid}`, JSON.stringify({ intro: true, lastEventAt: null, step: "MARKET" }));
  }, TEST_USER.uid);
  await signIn(page, "/ranking");

  const card = page.getByRole("complementary", { name: "OJT 진행" });
  await expect(card).toContainText("OJT 1/5");
  const next = card.getByRole("link", { name: "이어서" });
  await expect(next).toHaveAttribute("href", "/trade/GI");
  await next.click();
  await expect(page).toHaveURL(/\/trade\/GI$/);

  // 종목 화면을 열어 단계가 끝나면, 다음 단계(지정가 매수)를 큰 대화창으로 짚어 준다.
  const step = page.getByRole("dialog", { name: /OJT 2\/5 · 다음은 주문 화면/ });
  await expect(step).toBeVisible();
  await step.getByRole("button", { name: "네, 사장님" }).click();
  await expect(step).toBeHidden();

  // 이미 그 화면이라 이어서 버튼 없이 여기서 할 일만 말한다.
  await expect(card).toContainText("OJT 2/5");
  await expect(card.getByRole("link", { name: "이어서" })).toHaveCount(0);
});
