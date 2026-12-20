package org.lazy.oss.ipc;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;

/** 仅声明本项目用到的 Windows 命名管道 API，避免引入整个 jna-platform。 */
interface NamedPipeApi extends StdCallLibrary {

    NamedPipeApi INSTANCE = Native.load("kernel32", NamedPipeApi.class);

    Pointer CreateNamedPipeW(WString lpName, int dwOpenMode, int dwPipeMode, int nMaxInstances,
                             int nOutBufferSize, int nInBufferSize, int nDefaultTimeOut,
                             Pointer lpSecurityAttributes);

    boolean ConnectNamedPipe(Pointer hNamedPipe, Pointer lpOverlapped);

    boolean DisconnectNamedPipe(Pointer hNamedPipe);

    boolean CloseHandle(Pointer hObject);

    boolean ReadFile(Pointer hFile, byte[] lpBuffer, int nNumberOfBytesToRead,
                     IntByReference lpNumberOfBytesRead, Pointer lpOverlapped);

    boolean WriteFile(Pointer hFile, byte[] lpBuffer, int nNumberOfBytesToWrite,
                      IntByReference lpNumberOfBytesWritten, Pointer lpOverlapped);

    Pointer CreateFileW(WString lpFileName, int dwDesiredAccess, int dwShareMode,
                        Pointer lpSecurityAttributes, int dwCreationDisposition,
                        int dwFlagsAndAttributes, Pointer hTemplateFile);

    boolean WaitNamedPipeW(WString lpNamedPipeName, int nTimeOut);
}
