/** 서버 페이지 번호(int) 상한. */
export const MAX_PAGE = 2147483647

/** URL의 page 값을 0 이상 int 범위의 정수로 읽는다. 없거나 범위·형식이 맞지 않으면 첫 페이지(0)다. */
export function parsePageParam(raw: string | null): number {
  const requested = Number(raw ?? 0)
  return Number.isInteger(requested) && requested >= 0 && requested <= MAX_PAGE ? requested : 0
}
