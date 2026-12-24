package org.lazy.oss.service;

import org.lazy.oss.data.dto.BigFileInitRequest;
import org.lazy.oss.data.vo.BigFileAbortVO;
import org.lazy.oss.data.vo.BigFileCompleteVO;
import org.lazy.oss.data.vo.BigFileStatusVO;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.PageVO;

import java.io.InputStream;

/** 大文件分片上传：init → 逐片 uploadChunk → status → complete / abort。 */
public interface BigFileService {

    BigFileStatusVO init(BigFileInitRequest request);

    BigFileStatusVO uploadChunk(String uploadId, int index, InputStream input, long size);

    BigFileStatusVO status(String uploadId);

    BigFileCompleteVO complete(String uploadId);

    BigFileAbortVO abort(String uploadId, boolean force);

    /** 已完成的大文件（data/oss.db 的 big_files 表），默认按名称排序。 */
    PageVO<FileVO> list(int page, int size);

    /** 已完成的大文件，支持 name / size / id 排序与搜索。 */
    PageVO<FileVO> list(int page, int size, String sort, String search);

    /** 进行中的上传会话（data/oss.db 的 big_file_sessions 表）。 */
    PageVO<BigFileStatusVO> sessions(int page, int size);
}
