package org.lazy.oss.service;

/**
 * IPC 协议服务：输入一帧 JSON 请求载荷，返回一帧 JSON 响应载荷。
 *
 * <p>帧的读写和长度限制由 {@code io.ipc.NamedPipeServer} 负责，本接口只做协议解析与业务分派。</p>
 */
public interface IpcService {

    byte[] handle(byte[] requestPayload);
}
