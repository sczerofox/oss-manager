package org.lazy.oss.service;

import org.lazy.oss.data.vo.FileDeleteVO;
import org.lazy.oss.data.vo.FileBatchDeleteVO;
import org.lazy.oss.data.vo.FileScanVO;
import org.lazy.oss.data.vo.FileVO;
import org.lazy.oss.data.vo.PageVO;
import org.lazy.oss.entity.FileRecord;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;

/** 文件上传、列表、查询、下载与软删除。 */
public interface FileService {

    /**
     * 上传一个文件。目标 Bucket 固定为当前配置的 Bucket，不能通过参数指定。
     *
     * @param input        文件内容
     * @param declaredSize 客户端声明的大小（未知时传 -1）
     * @param originalName 原始文件名（显式 name 为空时使用）
     * @param project      目标 Project；空则用当前 Project（必须在当前 Bucket 下存在）
     * @param name         显式文件名；空则用 originalName
     */
    FileVO upload(InputStream input, long declaredSize, String originalName,
                  String project, String name);

    /**
     * 从 http/https URL 下载并作为普通文件入库。
     * 目标固定为当前 Bucket + 当前 Project；文件名优先用显式 fileName，否则取 URL 路径最后一段。
     */
    default FileVO uploadUrl(String url, String fileName) {
        return uploadUrl(url, fileName, null);
    }

    /**
     * 从 http/https URL 下载并作为普通文件入库，可显式指定扩展名。
     *
     * @param extension 文件扩展名（可带或不带点）；仅当 fileName 有值且其本身没有扩展名时生效，
     *                  fileName 为空时忽略
     */
    FileVO uploadUrl(String url, String fileName, String extension);

    /**
     * 扫描当前 Bucket + 当前 Project 目录，把目录下没有元数据的直接普通文件登记进 files 表。
     *
     * <p>目录中已有的同名记录或相同内容（MD5）不重复导入；非法文件名、子目录、符号链接与读取失败条目跳过并返回原因。
     * 本方法不校验口令，调用方（HTTP / IPC 接口）需先用当前账号口令做确认。</p>
     */
    FileScanVO scanCurrentProject();

    /**
     * 把已经落在临时目录里的文件导入仓库（大文件分片合并后使用）。
     * 会重新计算 MD5，并按当前 Bucket/Project 的判重规则入库。
     */
    FileVO importFile(Path source, long size, String fileName,
                      String bucket, String project, String expectedMd5);

    /**
     * 把合并后的大文件导入仓库；记录写入 data/oss.db 的 big_files 表，ID 使用 oss-big-file-*。
     * 判重范围仍是当前 Bucket + Project 的普通文件和大文件。
     */
    FileVO importBigFile(Path source, long size, String fileName,
                         String bucket, String project, String expectedMd5);

    /** 当前 Bucket + 当前 Project 下的文件，按名称排序后分页。 */
    PageVO<FileVO> list(int page, int size);

    /**
     * 文件列表：支持按文件名 / file_id 搜索，以及 name、size、id 三种排序。
     *
     * @param sort   name（默认）、size（大的在前）、id（入库顺序）；其它值报 OSS-001
     * @param search 文件名或 file_id 的不区分大小写子串；为空则不过滤
     */
    PageVO<FileVO> list(int page, int size, String sort, String search);

    /** 当前 Bucket + 当前 Project 下的大文件，按名称排序后分页。 */
    PageVO<FileVO> listBig(int page, int size);

    /** 大文件列表，支持与普通文件列表相同的搜索和排序参数。 */
    PageVO<FileVO> listBig(int page, int size, String sort, String search);

    FileVO get(String identifier);

    /** 按 file_id 跨普通/大文件索引查找有效记录（分享下载使用，不绑定当前上下文）。 */
    FileRecord findRecord(String fileId);

    Download download(String identifier);

    FileDeleteVO delete(String identifier);

    /** 批量软删除；逐项处理，单个失败不会阻断其它项，结果里分别返回成功和失败。 */
    FileBatchDeleteVO deleteBatch(List<String> identifiers);

    /** 下载需要的两样东西：记录和磁盘路径。 */
    record Download(FileRecord record, Path path) {
    }
}
