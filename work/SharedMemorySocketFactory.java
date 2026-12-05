package lab.validation;

import com.mysql.cj.conf.PropertySet;
import com.mysql.cj.protocol.ServerSession;
import com.mysql.cj.protocol.SocketConnection;
import com.mysql.cj.protocol.SocketFactory;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinNT.HANDLE;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Validation-only transport for isolated Windows MySQL, never part of the application. */
public final class SharedMemorySocketFactory implements SocketFactory {
    private static final Kernel32 WINDOWS = Kernel32.INSTANCE;
    private static final int BUFFER_SIZE = 16_000;
    private static final int MAPPING_WRITE = 2;
    private static final int EVENT_ACCESS = 0x00100002;
    private static final int WAIT_TIMEOUT = 258;

    @Override
    @SuppressWarnings("unchecked")
    public <T extends Closeable> T connect(String host, int port, PropertySet properties, int loginTimeout)
            throws IOException {
        String baseName = Objects.requireNonNull(System.getenv("TICKET_SHM_NAME"));
        return (T) open(baseName, loginTimeout > 0 ? loginTimeout : 5_000);
    }

    @Override
    public <T extends Closeable> T performTlsHandshake(SocketConnection connection, ServerSession session)
            throws IOException {
        throw new IOException("The local shared-memory validation socket requires sslMode=DISABLED");
    }

    // A single MySQL handshake slot returns the ID of each independent connection.
    private static synchronized Socket open(String baseName, int timeout) throws IOException {
        String prefix = baseName + "_";
        try (WindowsObjects handshake = new WindowsObjects()) {
            HANDLE request = WINDOWS.OpenEvent(EVENT_ACCESS, false, prefix + "CONNECT_REQUEST");
            if (request == null) {
                prefix = "Global\\" + prefix;
                request = handshake.event(prefix + "CONNECT_REQUEST");
            } else {
                handshake.handles.add(request);
            }
            HANDLE answer = handshake.event(prefix + "CONNECT_ANSWER");
            Pointer number = handshake.map(prefix + "CONNECT_DATA", Integer.BYTES);
            signal(request);
            if (WINDOWS.WaitForSingleObject(answer, timeout) != 0) {
                throw new SocketTimeoutException("MySQL did not answer the shared-memory handshake");
            }
            String connection = prefix + Integer.toUnsignedString(number.getInt(0)) + "_";
            return new MemorySocket(connection, timeout);
        }
    }

    private static IOException windowsError(String operation) {
        return new IOException(operation + ": Windows error " + WINDOWS.GetLastError());
    }

    private static void signal(HANDLE event) throws IOException {
        if (!WINDOWS.SetEvent(event)) {
            throw windowsError("SetEvent");
        }
    }

    private static final class WindowsObjects implements Closeable {
        private final List<HANDLE> handles = new ArrayList<>();
        private Pointer mapping;

        HANDLE event(String name) throws IOException {
            HANDLE handle = WINDOWS.OpenEvent(EVENT_ACCESS, false, name);
            if (handle == null) {
                throw windowsError("OpenEvent " + name);
            }
            handles.add(handle);
            return handle;
        }

        Pointer map(String name, int size) throws IOException {
            HANDLE handle = WINDOWS.OpenFileMapping(MAPPING_WRITE, false, name);
            if (handle == null) {
                throw windowsError("OpenFileMapping " + name);
            }
            handles.add(handle);
            mapping = WINDOWS.MapViewOfFile(handle, MAPPING_WRITE, 0, 0, size);
            if (mapping == null) {
                throw windowsError("MapViewOfFile " + name);
            }
            return mapping;
        }

        @Override
        public void close() {
            if (mapping != null) {
                WINDOWS.UnmapViewOfFile(mapping);
            }
            handles.forEach(WINDOWS::CloseHandle);
        }
    }

    private static final class MemorySocket extends Socket {
        private final WindowsObjects objects = new WindowsObjects();
        private final Pointer buffer;
        private final HANDLE clientRead;
        private final HANDLE clientWrote;
        private final HANDLE disconnected;
        private final HANDLE[] readEvents;
        private final HANDLE[] writeEvents;
        private int timeout;
        private boolean closed;
        private int offset;
        private int remaining;

        MemorySocket(String name, int handshakeTimeout) throws IOException {
            timeout = handshakeTimeout;
            try {
                buffer = objects.map(name + "DATA", BUFFER_SIZE + Integer.BYTES);
                clientRead = objects.event(name + "CLIENT_READ");
                clientWrote = objects.event(name + "CLIENT_WROTE");
                disconnected = objects.event(name + "CONNECTION_CLOSED");
                HANDLE serverRead = objects.event(name + "SERVER_READ");
                HANDLE serverWrote = objects.event(name + "SERVER_WROTE");
                readEvents = new HANDLE[] {serverWrote, disconnected};
                writeEvents = new HANDLE[] {serverRead, disconnected};
                signal(serverRead);
            } catch (IOException failure) {
                objects.close();
                throw failure;
            }
        }

        private boolean await(HANDLE[] events) throws IOException {
            int result = WINDOWS.WaitForMultipleObjects(events.length, events, false, timeout == 0 ? 15_000 : timeout);
            return switch (result) {
                case 0 -> true;
                case 1 -> false;
                case WAIT_TIMEOUT -> throw new SocketTimeoutException("MySQL shared-memory data transfer timed out");
                default -> throw windowsError("WaitForMultipleObjects");
            };
        }

        @Override
        public InputStream getInputStream() {
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    byte[] single = new byte[1];
                    return read(single, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(single[0]);
                }

                @Override
                public int available() {
                    return remaining;
                }

                @Override
                public int read(byte[] target, int start, int count) throws IOException {
                    Objects.checkFromIndexSize(start, count, target.length);
                    if (count == 0) {
                        return 0;
                    }
                    if (remaining == 0) {
                        if (!await(readEvents)) {
                            return -1;
                        }
                        remaining = buffer.getInt(0);
                        if (remaining <= 0 || remaining > BUFFER_SIZE) {
                            throw new IOException("Unexpected shared-memory frame length: " + remaining);
                        }
                        offset = Integer.BYTES;
                    }
                    int copied = Math.min(count, remaining);
                    buffer.read(offset, target, start, copied);
                    offset += copied;
                    remaining -= copied;
                    if (remaining == 0) {
                        signal(clientRead);
                    }
                    return copied;
                }
            };
        }

        @Override
        public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override
                public void write(int value) throws IOException {
                    write(new byte[] {(byte) value}, 0, 1);
                }

                @Override
                public void write(byte[] bytes, int start, int count) throws IOException {
                    Objects.checkFromIndexSize(start, count, bytes.length);
                    while (count > 0) {
                        if (!await(writeEvents)) {
                            throw new SocketException("MySQL closed the shared-memory connection");
                        }
                        int chunk = Math.min(count, BUFFER_SIZE);
                        buffer.setInt(0, chunk);
                        buffer.write(Integer.BYTES, bytes, start, chunk);
                        signal(clientWrote);
                        start += chunk;
                        count -= chunk;
                    }
                }
            };
        }

        @Override
        public void setSoTimeout(int milliseconds) {
            timeout = milliseconds;
        }

        @Override
        public int getSoTimeout() {
            return timeout;
        }

        @Override
        public boolean isConnected() {
            return !closed;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                WINDOWS.SetEvent(disconnected);
                objects.close();
            }
        }
    }
}
