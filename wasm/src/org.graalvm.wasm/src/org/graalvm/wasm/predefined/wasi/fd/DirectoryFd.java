/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * The Universal Permissive License (UPL), Version 1.0
 *
 * Subject to the condition set forth below, permission is hereby granted to any
 * person obtaining a copy of this software, associated documentation and/or
 * data (collectively the "Software"), free of charge and under any and all
 * copyright rights in the Software, and any and all patent rights owned or
 * freely licensable by each licensor hereunder covering either (i) the
 * unmodified Software as contributed to or provided by such licensor, or (ii)
 * the Larger Works (as defined below), to deal in both
 *
 * (a) the Software, and
 *
 * (b) any piece of software and/or hardware listed in the lrgrwrks.txt file if
 * one is included with the Software each a "Larger Work" to which the Software
 * is contributed by such licensors),
 *
 * without restriction, including without limitation the rights to copy, create
 * derivative works of, display, perform, and distribute the Software and make,
 * use, sell, offer for sale, import, export, have made, and have sold the
 * Software and the Larger Work(s), and to sublicense the foregoing rights on
 * either these or other terms.
 *
 * This license is subject to the following condition:
 *
 * The above copyright notice and either this complete permission notice or at a
 * minimum a reference to the UPL must be included in all copies or substantial
 * portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package org.graalvm.wasm.predefined.wasi.fd;

import static org.graalvm.wasm.predefined.wasi.FlagUtils.isSet;
import static org.graalvm.wasm.predefined.wasi.FlagUtils.isSubsetOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotLinkException;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.graalvm.wasm.memory.WasmMemory;
import org.graalvm.wasm.memory.WasmMemoryLibrary;
import org.graalvm.wasm.predefined.wasi.WasiClockTimeGetNode;
import org.graalvm.wasm.predefined.wasi.types.Dirent;
import org.graalvm.wasm.predefined.wasi.types.Errno;
import org.graalvm.wasm.predefined.wasi.types.Fdflags;
import org.graalvm.wasm.predefined.wasi.types.Filetype;
import org.graalvm.wasm.predefined.wasi.types.Fstflags;
import org.graalvm.wasm.predefined.wasi.types.Lookupflags;
import org.graalvm.wasm.predefined.wasi.types.Oflags;
import org.graalvm.wasm.predefined.wasi.types.Rights;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.TruffleFile;
import com.oracle.truffle.api.nodes.Node;

/**
 * File descriptor representing a directory.
 */
class DirectoryFd extends Fd {

    private enum FinalSymlinkPolicy {
        NoFollow,
        Follow,
        FollowAllowMissingTarget
    }

    private final FdManager fdManager;
    private final PreopenedDirectory preopenedRoot;
    private final TruffleFile virtualFile;

    protected DirectoryFd(FdManager fdManager, TruffleFile virtualFile, PreopenedDirectory preopenedRoot, long fsRightsBase, long fsRightsInheriting, short fsFlags) {
        super(Filetype.Directory, fsRightsBase, fsRightsInheriting, fsFlags);
        this.fdManager = fdManager;
        this.virtualFile = virtualFile.normalize();
        this.preopenedRoot = preopenedRoot;
    }

    /**
     * Reads a guest path string from memory, resolves it relative to this directory fd's virtual
     * location, and rejects lexical escapes from the preopened virtual root.
     */
    private TruffleFile resolveVirtualFile(Node node, WasmMemory memory, int pathAddress, int pathLength) {
        FdUtils.validateU32MemoryRange(memory, pathAddress, pathLength);
        final String path = memory.readString(pathAddress, pathLength, node);
        return preopenedRoot.containedVirtualFile(virtualFile.resolve(path));
    }

    /**
     * Maps a virtual child path to a host path according to the requested final-symlink policy.
     * <p>
     * Intermediate components are resolved on the host and must stay inside the preopened root. The
     * final component is either kept unresolved, followed, or followed with a missing target
     * allowed for {@code path_open(O_CREAT)}.
     */
    private TruffleFile resolveHostFile(TruffleFile virtualChildFile, FinalSymlinkPolicy finalSymlinkPolicy) throws IOException, SecurityException {
        final TruffleFile lexicalHostChildFile = preopenedRoot.virtualFileToHostFile(virtualChildFile);
        if (lexicalHostChildFile == null) {
            return null;
        }
        final TruffleFile hostChildFile = resolveWithCanonicalParent(lexicalHostChildFile);
        if (hostChildFile == null) {
            return null;
        }

        if (finalSymlinkPolicy == FinalSymlinkPolicy.NoFollow) {
            return hostChildFile;
        }
        if (isSymbolicLink(hostChildFile)) {
            // Canonicalize the parent chain first, then resolve the final symlink from that real
            // parent so relative targets and escape checks both match the host filesystem.
            final boolean allowMissingTargetOfFinalSymlink = finalSymlinkPolicy == FinalSymlinkPolicy.FollowAllowMissingTarget;
            return resolveFollowedFinalSymlink(hostChildFile, allowMissingTargetOfFinalSymlink);
        }
        if (hostChildFile.exists()) {
            return preopenedRoot.containedHostFile(hostChildFile.getCanonicalFile());
        }
        return hostChildFile;
    }

    /**
     * Resolves a final symlink explicitly, following chains of final symlinks while preserving the
     * distinction between missing targets, actual symlink loops, and other host failures.
     */
    private TruffleFile resolveFollowedFinalSymlink(TruffleFile hostSymlinkFile, boolean allowMissingTarget) throws IOException, SecurityException {
        final Set<String> visitedPaths = new HashSet<>();
        TruffleFile currentFile = hostSymlinkFile;
        while (true) {
            final String currentPath = currentFile.normalize().getPath();
            if (!visitedPaths.add(currentPath)) {
                throw new FileSystemLoopException(hostSymlinkFile.getPath());
            }
            final TruffleFile linkTarget;
            try {
                linkTarget = currentFile.readSymbolicLink();
            } catch (NoSuchFileException e) {
                if (!allowMissingTarget) {
                    throw new NoSuchFileException(hostSymlinkFile.getPath());
                }
                return currentFile;
            } catch (NotLinkException | UnsupportedOperationException e) {
                if (currentFile.exists()) {
                    return preopenedRoot.containedHostFile(currentFile.getCanonicalFile());
                }
                if (!allowMissingTarget) {
                    throw new NoSuchFileException(hostSymlinkFile.getPath());
                }
                return currentFile;
            }
            final TruffleFile currentParent = currentFile.getParent();
            currentFile = linkTarget.isAbsolute() || currentParent == null ? linkTarget : currentParent.resolve(linkTarget.getPath());
            currentFile = resolveWithCanonicalParent(currentFile.normalize());
            if (currentFile == null) {
                return null;
            }
        }
    }

    /**
     * Canonicalizes the parent chain of a host path, verifies that parent stays inside the
     * preopened root, and then reattaches the final path segment without resolving it. Paths that
     * already denote the preopened root itself are returned unchanged.
     */
    private TruffleFile resolveWithCanonicalParent(TruffleFile hostChildFile) throws IOException, SecurityException {
        if (preopenedRoot.isHostRoot(hostChildFile)) {
            // Paths like "." or "dir/.." may normalize to the preopened root itself. Treat that
            // as an in-sandbox result instead of canonicalizing the parent one level above it.
            return hostChildFile;
        }

        final TruffleFile hostParent = hostChildFile.getParent();
        if (hostParent == null) {
            // No parent component to canonicalize. This is effectively just a containment check on
            // the path itself.
            return preopenedRoot.containedHostFile(hostChildFile);
        }
        final TruffleFile canonicalParent = preopenedRoot.containedHostFile(hostParent.getCanonicalFile());
        if (canonicalParent == null) {
            // The parent resolves outside the preopened root, so the requested path must be
            // rejected as an escape.
            return null;
        }
        return preopenedRoot.containedHostFile(canonicalParent.resolve(hostChildFile.getName()));
    }

    /**
     * Convenience wrapper that reads a guest path from memory and resolves it using the default
     * no-follow sandboxing policy.
     */
    private TruffleFile resolveHostFile(Node node, WasmMemory memory, int pathAddress, int pathLength) throws IOException, SecurityException {
        final TruffleFile virtualChildFile = resolveVirtualFile(node, memory, pathAddress, pathLength);
        if (virtualChildFile == null) {
            return null;
        }

        return resolveHostFile(virtualChildFile, FinalSymlinkPolicy.NoFollow);
    }

    /**
     * Reads a guest path from memory and resolves it according to the provided WASI lookup flags.
     * <p>
     * Without {@code LOOKUP_SYMLINK_FOLLOW}, this applies the default no-follow policy. With that
     * flag set, the host path is canonicalized and then rechecked for containment in the preopened
     * root.
     */
    private TruffleFile resolveHostFile(Node node, WasmMemory memory, int pathAddress, int pathLength, int lookupFlags) throws IOException, SecurityException {
        final TruffleFile virtualChildFile = resolveVirtualFile(node, memory, pathAddress, pathLength);
        if (virtualChildFile == null) {
            return null;
        }
        if (!isSet(lookupFlags, Lookupflags.SymlinkFollow)) {
            return resolveHostFile(virtualChildFile, FinalSymlinkPolicy.NoFollow);
        }
        return resolveHostFile(virtualChildFile, FinalSymlinkPolicy.Follow);
    }

    private static Errno errnoForIoException(IOException e) {
        if (e instanceof NoSuchFileException) {
            return Errno.Noent;
        }
        if (e instanceof FileSystemLoopException) {
            return Errno.Loop;
        }
        if (e instanceof FileAlreadyExistsException) {
            return Errno.Exist;
        }
        if (e instanceof NotLinkException) {
            return Errno.Nolink;
        }
        if (e instanceof DirectoryNotEmptyException) {
            return Errno.Notempty;
        }
        return Errno.Io;
    }

    @Override
    public Errno filestatGet(Node node, WasmMemory memory, int resultAddress) {
        if (!isSet(fsRightsBase, Rights.FdFilestatGet)) {
            return Errno.Notcapable;
        }
        final TruffleFile hostFile = preopenedRoot.virtualFileToHostFile(virtualFile);
        if (hostFile == null) {
            return Errno.Noent;
        }
        return FdUtils.writeFilestat(node, memory, resultAddress, hostFile, FdUtils.FOLLOW_LINKS);
    }

    @Override
    public Errno pathCreateDirectory(Node node, WasmMemory memory, int pathAddress, int pathLength) {
        if (!isSet(fsRightsBase, Rights.PathCreateDirectory)) {
            return Errno.Notcapable;
        }

        try {
            final TruffleFile hostChildFile = resolveHostFile(node, memory, pathAddress, pathLength);
            if (hostChildFile == null) {
                return Errno.Noent;
            }
            hostChildFile.createDirectory();
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (UnsupportedOperationException e) {
            return Errno.Io;
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    @Override
    public Errno pathFilestatGet(Node node, WasmMemory memory, int flags, int pathAddress, int pathLength, int resultAddress) {
        if (!isSet(fsRightsBase, Rights.PathFilestatGet)) {
            return Errno.Notcapable;
        }

        final boolean followSymlinks = isSet(flags, Lookupflags.SymlinkFollow);
        final TruffleFile hostChildFile;
        try {
            hostChildFile = resolveHostFile(node, memory, pathAddress, pathLength, flags);
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        if (hostChildFile == null) {
            return Errno.Noent;
        }
        return FdUtils.writeFilestat(node, memory, resultAddress, hostChildFile, FdUtils.linkOptions(followSymlinks));
    }

    @Override
    public Errno pathFilestatSetTimes(Node node, WasmMemory memory, int flags, int pathAddress, int pathLength, long atim, long mtim, int fstFlags) {
        if (!isSet(fsRightsBase, Rights.PathFilestatSetTimes)) {
            return Errno.Notcapable;
        }
        final boolean followSymlinks = isSet(flags, Lookupflags.SymlinkFollow);
        final LinkOption[] linkOptions = FdUtils.linkOptions(followSymlinks);
        try {
            final TruffleFile hostChildFile = resolveHostFile(node, memory, pathAddress, pathLength, flags);
            if (hostChildFile == null) {
                return Errno.Noent;
            }
            if (isSet(fstFlags, Fstflags.Atim)) {
                hostChildFile.setLastAccessTime(FileTime.from(atim, TimeUnit.NANOSECONDS), linkOptions);
            }
            if (isSet(fstFlags, Fstflags.AtimNow)) {
                hostChildFile.setLastAccessTime(FileTime.from(WasiClockTimeGetNode.realtimeNow(), TimeUnit.NANOSECONDS), linkOptions);
            }
            if (isSet(fstFlags, Fstflags.Mtim)) {
                hostChildFile.setLastModifiedTime(FileTime.from(mtim, TimeUnit.NANOSECONDS), linkOptions);
            }
            if (isSet(fstFlags, Fstflags.MtimNow)) {
                hostChildFile.setLastModifiedTime(FileTime.from(WasiClockTimeGetNode.realtimeNow(), TimeUnit.NANOSECONDS), linkOptions);
            }
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    @Override
    public Errno pathLink(Node node, WasmMemory memory, int oldFlags, int oldPathAddress, int oldPathLength, Fd newFd, int newPathAddress, int newPathLength) {
        if (!isSet(fsRightsBase, Rights.PathLinkSource) || !isSet(newFd.fsRightsBase, Rights.PathLinkTarget)) {
            return Errno.Notcapable;
        }
        try {
            final TruffleFile oldHostChildFile = resolveHostFile(node, memory, oldPathAddress, oldPathLength, oldFlags);
            if (oldHostChildFile == null) {
                return Errno.Noent;
            }
            if (!(newFd instanceof DirectoryFd newDirFd)) {
                return Errno.Notdir;
            }
            final TruffleFile newHostChildFile = newDirFd.resolveHostFile(node, memory, newPathAddress, newPathLength);
            if (newHostChildFile == null) {
                return Errno.Noent;
            }
            newHostChildFile.createLink(oldHostChildFile);
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (UnsupportedOperationException e) {
            return Errno.Io;
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    @Override
    public Errno pathOpen(Node node, WasmMemory memory, int dirFlags, int pathAddress, int pathLength, short childOflags, long childFsRightsBase, long childFsRightsInheriting, short childFdFlags,
                    int fdAddress) {
        // Check that the rights of the newly created fd and any derived fd are both a subset of
        // fsRightsInheriting. Note that childFsRightsInheriting is not necessarily a subset of
        // childFsRightsBase. See the javadoc for Fd#fsRightsInheriting.
        if (!isSet(fsRightsBase, Rights.PathOpen) || !isSubsetOf(childFsRightsBase, fsRightsInheriting) || !isSubsetOf(childFsRightsInheriting, fsRightsInheriting)) {
            return Errno.Notcapable;
        }

        final boolean followSymlinks = isSet(dirFlags, Lookupflags.SymlinkFollow);
        try {
            final TruffleFile virtualChildFile = resolveVirtualFile(node, memory, pathAddress, pathLength);
            if (virtualChildFile == null) {
                return Errno.Noent;
            }
            final boolean createRequested = isSet(childOflags, Oflags.Creat);
            final boolean exclusiveRequested = isSet(childOflags, Oflags.Excl);
            if (exclusiveRequested && (followSymlinks || createRequested)) {
                // Check the final directory entry itself before resolving a followed final
                // symlink, which may be dangling or point outside the preopened directory.
                final TruffleFile lexicalHostChildFile = resolveHostFile(virtualChildFile, FinalSymlinkPolicy.NoFollow);
                if (lexicalHostChildFile == null) {
                    return Errno.Noent;
                }
                if (isSymbolicLink(lexicalHostChildFile)) {
                    return Errno.Exist;
                }
                if (createRequested && lexicalHostChildFile.exists()) {
                    return Errno.Exist;
                }
            }
            final FinalSymlinkPolicy finalSymlinkPolicy;
            if (followSymlinks && createRequested) {
                finalSymlinkPolicy = FinalSymlinkPolicy.FollowAllowMissingTarget;
            } else if (followSymlinks) {
                finalSymlinkPolicy = FinalSymlinkPolicy.Follow;
            } else {
                finalSymlinkPolicy = FinalSymlinkPolicy.NoFollow;
            }
            final TruffleFile resolvedHostChildFile = resolveHostFile(virtualChildFile, finalSymlinkPolicy);
            if (resolvedHostChildFile == null) {
                return Errno.Noent;
            }
            // As they are non-null, virtualChildFile and resolvedHostChildFile are guaranteed to be
            // contained in preopenedRoot.

            if (isSet(childFdFlags, Fdflags.Rsync)) {
                // Not supported.
                return Errno.Inval;
            }

            if (!followSymlinks && isSymbolicLink(resolvedHostChildFile)) {
                return createRequested && exclusiveRequested ? Errno.Exist : Errno.Loop;
            }

            if (isSet(childOflags, Oflags.Directory)) {
                final boolean exists = resolvedHostChildFile.exists();
                if (createRequested && exclusiveRequested && exists) {
                    return Errno.Exist;
                }
                final boolean isDirectory = exists &&
                                resolvedHostChildFile.getAttribute(TruffleFile.IS_DIRECTORY, FdUtils.linkOptions(followSymlinks));
                if (isDirectory) {
                    final TruffleFile directoryVirtualFile = followSymlinks ? preopenedRoot.hostFileToVirtualFile(resolvedHostChildFile) : virtualChildFile;
                    if (directoryVirtualFile == null) {
                        return Errno.Noent;
                    }
                    final int fd = fdManager.put(new DirectoryFd(fdManager, directoryVirtualFile, preopenedRoot, childFsRightsBase, childFsRightsInheriting, childFdFlags));
                    WasmMemoryLibrary.getUncached().store_i32(memory, node, fdAddress, fd);
                    return Errno.Success;
                } else {
                    return Errno.Notdir;
                }
            } else {
                if (resolvedHostChildFile.isDirectory(FdUtils.linkOptions(followSymlinks))) {
                    // A directory cannot be backed by a file channel. Report EISDIR (as other
                    // runtimes do) rather than EIO, so guests such as Go's os.Open can retry with
                    // O_DIRECTORY.
                    return createRequested && exclusiveRequested ? Errno.Exist : Errno.Isdir;
                }
                // FileFd uses CREATE_NEW to preserve atomic exclusive creation. The lexical
                // existence check above handles directories and symlinks that do not reach
                // FileFd; keep this option as the race-safe backstop for regular files.
                final int fd = fdManager.put(new FileFd(resolvedHostChildFile, childOflags, childFsRightsBase, childFsRightsInheriting, childFdFlags, followSymlinks));
                WasmMemoryLibrary.getUncached().store_i32(memory, node, fdAddress, fd);
                return Errno.Success;
            }
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IllegalArgumentException e) {
            return Errno.Inval;
        } catch (SecurityException e) {
            return Errno.Acces;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (UnsupportedOperationException e) {
            return Errno.Io;
        }
    }

    /**
     * Best-effort symlink probe used for errno shaping in path operations. It relies on readlink
     * instead of basic:isSymbolicLink metadata so plain opens keep working on custom file systems
     * that do not expose that attribute.
     */
    private static boolean isSymbolicLink(TruffleFile file) throws IOException, SecurityException {
        try {
            file.readSymbolicLink();
            return true;
        } catch (NotLinkException | NoSuchFileException | UnsupportedOperationException e) {
            return false;
        }
    }

    @Override
    public Errno readdir(Node node, WasmMemory memory, int bufAddress, int bufLength, long cookie, int sizeAddress) {
        if (!isSet(fsRightsBase, Rights.FdReaddir)) {
            return Errno.Notcapable;
        }
        try {
            FdUtils.validateU32MemoryRange(memory, bufAddress, bufLength);
            // The directory must be listed on the host: the virtual path is only meaningful
            // inside the guest and may not exist (or be a different directory) on the host.
            final TruffleFile hostDirectory = preopenedRoot.virtualFileToHostFile(virtualFile);
            if (hostDirectory == null) {
                return Errno.Noent;
            }
            Collection<TruffleFile> hostChildren = hostDirectory.list();
            List<TruffleFile> entries = new ArrayList<>(hostChildren.size() + 2);
            entries.add(virtualFile.resolve("."));
            entries.add(virtualFile.resolve(".."));
            for (TruffleFile hostChild : hostChildren) {
                entries.add(virtualFile.resolve(hostChild.getName()));
            }
            final LinkOption[] linkOptions = FdUtils.NOFOLLOW_LINKS;

            int bufPointer = bufAddress;
            int bufEnd = bufAddress + bufLength;
            long currentEntry = 0;

            WasmMemoryLibrary memories = WasmMemoryLibrary.getUncached();

            for (TruffleFile file : entries) {
                // Only write entries whose index is past the received "cookie"
                if (currentEntry >= cookie) {
                    byte[] name = file.getName().getBytes(StandardCharsets.UTF_8);
                    final boolean syntheticDirectoryEntry = ".".equals(file.getName()) || "..".equals(file.getName());
                    final TruffleFile metadataFile = syntheticDirectoryEntry ? null : preopenedRoot.virtualFileToHostFile(file);
                    final long syntheticInode = syntheticDirectoryEntry ? inodeOrZero(preopenedRoot.virtualFileToHostFile(file)) : 0;

                    if (bufEnd - bufPointer >= Dirent.BYTES) {
                        bufPointer += syntheticDirectoryEntry
                                        ? FdUtils.writeSyntheticDirent(node, memory, bufPointer, name.length, currentEntry + 1, syntheticInode, Filetype.Directory)
                                        : FdUtils.writeDirent(node, memory, bufPointer, metadataFile, name.length, currentEntry + 1, linkOptions);
                    } else {
                        // Write dirent to temp buffer and truncate
                        byte[] dirent = syntheticDirectoryEntry
                                        ? FdUtils.writeSyntheticDirentToByteArray(name.length, currentEntry + 1, syntheticInode, Filetype.Directory)
                                        : FdUtils.writeDirentToByteArray(metadataFile, name.length, currentEntry + 1, linkOptions);
                        for (int i = 0; bufPointer < bufEnd; i++, bufPointer++) {
                            assert i < dirent.length;
                            memories.store_i32_8(memory, node, bufPointer, dirent[i]);
                        }
                        assert bufPointer == bufEnd;
                        break;
                    }

                    if (bufEnd - bufPointer >= name.length) {
                        bufPointer += memory.writeString(node, file.getName(), bufPointer);
                    } else {
                        // Truncate file name
                        for (int i = 0; bufPointer < bufEnd; i++, bufPointer++) {
                            assert i < name.length;
                            memories.store_i32_8(memory, node, bufPointer, name[i]);
                        }
                        assert bufPointer == bufEnd;
                        break;
                    }
                }
                currentEntry++;
            }
            memories.store_i32(memory, node, sizeAddress, bufPointer - bufAddress);
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (SecurityException e) {
            return Errno.Acces;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (UnsupportedOperationException e) {
            return Errno.Io;
        }
        return Errno.Success;
    }

    private static long inodeOrZero(TruffleFile file) throws IOException {
        if (file == null) {
            return 0;
        }
        try {
            return file.getAttribute(TruffleFile.UNIX_INODE, FdUtils.NOFOLLOW_LINKS);
        } catch (UnsupportedOperationException e) {
            return 0;
        }
    }

    @Override
    public int pathReadLink(Node node, WasmMemory memory, int pathAddress, int pathLength, int buf, int bufLen, int sizeAddress) {
        if (!isSet(fsRightsBase, Rights.PathReadlink)) {
            return Errno.Notcapable.ordinal();
        }
        try {
            final TruffleFile hostChildFile = resolveHostFile(node, memory, pathAddress, pathLength);
            if (hostChildFile == null) {
                return Errno.Noent.ordinal();
            }
            final TruffleFile link = hostChildFile.readSymbolicLink();
            final TruffleFile virtualLink = preopenedRoot.hostFileToVirtualFile(link);
            if (virtualLink == null) {
                return Errno.Noent.ordinal();
            }
            FdUtils.validateU32MemoryRange(memory, buf, bufLen);
            final String content = virtualLink.getPath();
            int bytesWritten = memory.writeString(node, content, buf, bufLen);
            WasmMemoryLibrary.getUncached().store_i32(memory, node, sizeAddress, bytesWritten);
            return Errno.Success.ordinal();
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault.ordinal();
        } catch (IOException e) {
            return errnoForIoException(e).ordinal();
        } catch (UnsupportedOperationException e) {
            return Errno.Io.ordinal();
        } catch (SecurityException e) {
            return Errno.Acces.ordinal();
        }
    }

    @Override
    public Errno pathRemoveDirectory(Node node, WasmMemory memory, int pathAddress, int pathLength) {
        if (!isSet(fsRightsBase, Rights.PathRemoveDirectory)) {
            return Errno.Notcapable;
        }
        try {
            final TruffleFile hostChildFile = resolveHostFile(node, memory, pathAddress, pathLength);
            if (hostChildFile == null) {
                return Errno.Noent;
            }
            if (!hostChildFile.getAttribute(TruffleFile.IS_DIRECTORY, FdUtils.NOFOLLOW_LINKS)) {
                return Errno.Notdir;
            }
            hostChildFile.delete();
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    @Override
    @CompilerDirectives.TruffleBoundary
    public Errno pathRename(Node node, WasmMemory memory, int oldPathAddress, int oldPathLength, Fd newFd, int newPathAddress, int newPathLength) {
        if (!isSet(fsRightsBase, Rights.PathRenameSource) || !isSet(newFd.fsRightsBase, Rights.PathRenameTarget)) {
            return Errno.Notcapable;
        }
        try {
            final TruffleFile oldHostChildFile = resolveHostFile(node, memory, oldPathAddress, oldPathLength);
            if (oldHostChildFile == null) {
                return Errno.Noent;
            }
            if (!(newFd instanceof DirectoryFd newDirFd)) {
                return Errno.Notdir;
            }
            final TruffleFile newHostChildFile = newDirFd.resolveHostFile(node, memory, newPathAddress, newPathLength);
            if (newHostChildFile == null) {
                return Errno.Noent;
            }
            oldHostChildFile.move(newHostChildFile);
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (UnsupportedOperationException e) {
            return Errno.Io;
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    @Override
    public Errno pathSymlink(Node node, WasmMemory memory, int oldPathAddress, int oldPathLength, int newPathAddress, int newPathLength) {
        if (!isSet(fsRightsBase, Rights.PathSymlink)) {
            return Errno.Notcapable;
        }
        try {
            final TruffleFile oldHostChildFile = resolveHostFile(node, memory, oldPathAddress, oldPathLength);
            if (oldHostChildFile == null) {
                return Errno.Noent;
            }
            final TruffleFile newHostChildFile = resolveHostFile(node, memory, newPathAddress, newPathLength);
            if (newHostChildFile == null) {
                return Errno.Noent;
            }
            newHostChildFile.createSymbolicLink(oldHostChildFile);
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (UnsupportedOperationException e) {
            return Errno.Io;
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }

    @Override
    public Errno pathUnlinkFile(Node node, WasmMemory memory, int pathAddress, int pathLength) {
        if (!isSet(fsRightsBase, Rights.PathUnlinkFile)) {
            return Errno.Notcapable;
        }
        try {
            final TruffleFile hostChildFile = resolveHostFile(node, memory, pathAddress, pathLength);
            if (hostChildFile == null) {
                return Errno.Noent;
            }
            if (hostChildFile.getAttribute(TruffleFile.IS_DIRECTORY, FdUtils.NOFOLLOW_LINKS)) {
                return Errno.Isdir;
            }
            hostChildFile.delete();
        } catch (IndexOutOfBoundsException e) {
            return Errno.Fault;
        } catch (IOException e) {
            return errnoForIoException(e);
        } catch (SecurityException e) {
            return Errno.Acces;
        }
        return Errno.Success;
    }
}
