package org.lazy.oss.data.vo;

import java.util.List;

/** 一个 Bucket 的展示信息（名称、是否当前、包含的 Project）。 */
public record BucketVO(String name, boolean current, String path, List<ProjectVO> projects) {
}
