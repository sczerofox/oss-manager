package org.lazy.oss.data.vo;

/** 一条持久化链接及其与当前访问前缀的比对结果。 */
public record LinkConsistencyItemVO(
        String type,
        String location,
        String description,
        String storedUrl,
        String storedPrefix,
        String expectedUrl,
        boolean consistent) {
}
