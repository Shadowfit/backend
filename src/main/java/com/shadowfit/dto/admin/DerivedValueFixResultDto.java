package com.shadowfit.dto.admin;

/**
 * 다시 계산한 결과.
 *
 * @param changed   바꾼 수
 * @param unchanged 이미 맞거나(다시 실행한 경우 포함) 원본이 없어 그대로 둔 수
 * @param failed    처리하지 못한 수. 나머지는 저장됐으니 다시 실행하면 된다
 */
public record DerivedValueFixResultDto(int changed, int unchanged, int failed) {
}
