/*
 * Copyright (c) 2025, 2025, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package com.oracle.truffle.espresso.impl.jvmci.external;

import java.lang.reflect.Array;
import java.util.List;
import java.util.Set;

import com.oracle.truffle.api.CompilerDirectives;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.dsl.Bind;
import com.oracle.truffle.api.dsl.Cached;
import com.oracle.truffle.api.dsl.Cached.Exclusive;
import com.oracle.truffle.api.dsl.Cached.Shared;
import com.oracle.truffle.api.dsl.Fallback;
import com.oracle.truffle.api.dsl.Specialization;
import com.oracle.truffle.api.interop.ArityException;
import com.oracle.truffle.api.interop.HeapIsolationException;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.interop.InvalidArrayIndexException;
import com.oracle.truffle.api.interop.TruffleObject;
import com.oracle.truffle.api.interop.UnknownIdentifierException;
import com.oracle.truffle.api.interop.UnsupportedMessageException;
import com.oracle.truffle.api.interop.UnsupportedTypeException;
import com.oracle.truffle.api.library.CachedLibrary;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.profiles.InlinedBranchProfile;
import com.oracle.truffle.api.profiles.InlinedConditionProfile;
import com.oracle.truffle.espresso.EspressoLanguage;
import com.oracle.truffle.espresso.classfile.JavaKind;
import com.oracle.truffle.espresso.classfile.attributes.Attribute;
import com.oracle.truffle.espresso.classfile.attributes.AttributedElement;
import com.oracle.truffle.espresso.classfile.attributes.PermittedSubclassesAttribute;
import com.oracle.truffle.espresso.classfile.attributes.RecordAttribute;
import com.oracle.truffle.espresso.classfile.attributes.RecordAttribute.RecordComponentInfo;
import com.oracle.truffle.espresso.classfile.descriptors.ByteSequence;
import com.oracle.truffle.espresso.classfile.descriptors.ParserSymbols.ParserNames;
import com.oracle.truffle.espresso.classfile.descriptors.Symbol;
import com.oracle.truffle.espresso.classfile.descriptors.Type;
import com.oracle.truffle.espresso.classfile.descriptors.TypeSymbols;
import com.oracle.truffle.espresso.classfile.descriptors.Validation;
import com.oracle.truffle.espresso.constantpool.RuntimeConstantPool;
import com.oracle.truffle.espresso.descriptors.EspressoSymbols.Names;
import com.oracle.truffle.espresso.impl.ArrayKlass;
import com.oracle.truffle.espresso.impl.ContextAccess;
import com.oracle.truffle.espresso.impl.Field;
import com.oracle.truffle.espresso.impl.KeysArray;
import com.oracle.truffle.espresso.impl.Klass;
import com.oracle.truffle.espresso.impl.Method;
import com.oracle.truffle.espresso.impl.ObjectKlass;
import com.oracle.truffle.espresso.impl.PrimitiveKlass;
import com.oracle.truffle.espresso.impl.jvmci.JVMCIUtils;
import com.oracle.truffle.espresso.meta.EspressoError;
import com.oracle.truffle.espresso.meta.Meta;
import com.oracle.truffle.espresso.runtime.EspressoContext;
import com.oracle.truffle.espresso.runtime.EspressoException;
import com.oracle.truffle.espresso.runtime.staticobject.StaticObject;
import com.oracle.truffle.espresso.substitutions.continuations.Target_org_graalvm_continuations_IdentityHashCodes;
import com.oracle.truffle.espresso.vm.InterpreterToVM;
import com.oracle.truffle.espresso.vm.UnsafeAccess;
import sun.misc.Unsafe;

/**
 * Interop entrypoint that exposes selected JVMCI operations to the external Espresso VMAccess
 * bridge.
 */
@ExportLibrary(InteropLibrary.class)
public final class JVMCIInteropHelper implements ContextAccess, TruffleObject {
    private static final KeysArray<String> ALL_MEMBERS;
    private static final Set<String> ALL_MEMBERS_SET;

    static {
        String[] members = {
                        InvokeMember.GET_FLAGS,
                        InvokeMember.GET_NAME,
                        InvokeMember.GET_INSTANCE_FIELDS,
                        InvokeMember.GET_STATIC_FIELDS,
                        InvokeMember.LOOKUP_INSTANCE_TYPE,
                        InvokeMember.IS_ASSIGNABLE_FROM,
                        InvokeMember.GET_INTERFACES,
                        InvokeMember.GET_RECORD_COMPONENTS,
                        InvokeMember.INITIALIZE,
                        InvokeMember.LINK,
                        InvokeMember.IS_INITIALIZED,
                        InvokeMember.IS_LINKED,
                        InvokeMember.GET_CLASS_INITIALIZER,
                        InvokeMember.GET_DECLARED_METHODS,
                        InvokeMember.GET_DECLARED_CONSTRUCTORS,
                        InvokeMember.GET_ALL_METHODS,
                        InvokeMember.GET_ANNOTATION_DATA,
                        InvokeMember.HAS_SAME_CLASSLOADER,
                        InvokeMember.DECLARES_DEFAULT_METHODS,
                        InvokeMember.HAS_DEFAULT_METHODS,
                        InvokeMember.IS_LEAF_CLASS,
                        InvokeMember.GET_CONSTANT_POOL,
                        InvokeMember.GET_SOURCE_FILENAME,
                        InvokeMember.ESPRESSO_SINGLE_IMPLEMENTOR,
                        InvokeMember.TO_GUEST_STRING,
                        InvokeMember.TO_GUEST_PRIMITIVE_ARRAY,
                        InvokeMember.CLONE_PRIMITIVE_ARRAY,
                        InvokeMember.MAKE_IDENTITY_HASH_CODE,
                        InvokeMember.NEW_OBJECT_ARRAY,
                        InvokeMember.NEW_PRIMITIVE_ARRAY,
                        InvokeMember.GET_RAW_ANNOTATION_BYTES,
                        InvokeMember.HAS_ANNOTATIONS,
                        InvokeMember.GET_DECLARED_TYPES,
                        InvokeMember.COPY_BYTE_ARRAY,
                        InvokeMember.GET_VM_FIELD,
                        InvokeMember.GET_VM_METHOD,
                        InvokeMember.GET_ENCLOSING_TYPE,
                        InvokeMember.GET_PERMITTED_SUBCLASSES,
                        InvokeMember.HAS_ENCLOSING_METHOD_INFO,
                        InvokeMember.HAS_SIMPLE_BINARY_NAME,
                        InvokeMember.GET_TYPE_FOR_STATIC_BASE,
                        InvokeMember.IS_RECORD,
                        InvokeMember.GET_VTABLE_LENGTH,
                        InvokeMember.RESOLVE_METHOD,
                        InvokeMember.GET_VTABLE_INDEX_FOR_INTERFACE_METHOD,
                        InvokeMember.RESOLVE_INVOKE_BASIC_TARGET,
                        InvokeMember.RESOLVE_LINK_TO_TARGET,
                        InvokeMember.GET_REFLECT_FIELD,
                        InvokeMember.GET_REFLECT_EXECUTABLE,
                        InvokeMember.READ_OBJECT_ARRAY_ELEMENT,
                        InvokeMember.GET_EXCEPTION_OBJECT,
                        InvokeMember.WRITE_FIELD,
        };
        ALL_MEMBERS = new KeysArray<>(members);
        ALL_MEMBERS_SET = Set.of(members);
    }

    private final EspressoContext context;

    public JVMCIInteropHelper(EspressoContext context) {
        this.context = context;
    }

    @Override
    public EspressoContext getContext() {
        return context;
    }

    @ExportMessage
    abstract static class InvokeMember {
        static final String GET_FLAGS = "getFlags";
        static final String GET_NAME = "getName";
        static final String GET_INSTANCE_FIELDS = "getInstanceFields";
        static final String GET_STATIC_FIELDS = "getStaticFields";
        static final String LOOKUP_INSTANCE_TYPE = "lookupInstanceType";
        static final String INITIALIZE = "initialize";
        static final String LINK = "link";
        static final String IS_INITIALIZED = "isInitialized";
        static final String IS_LINKED = "isLinked";
        static final String IS_ASSIGNABLE_FROM = "isAssignableFrom";
        static final String GET_INTERFACES = "getInterfaces";
        static final String GET_RECORD_COMPONENTS = "getRecordComponents";
        static final String GET_CLASS_INITIALIZER = "getClassInitializer";
        static final String GET_DECLARED_METHODS = "getDeclaredMethods";
        static final String GET_DECLARED_CONSTRUCTORS = "getDeclaredConstructors";
        static final String GET_ALL_METHODS = "getAllMethods";
        static final String GET_ANNOTATION_DATA = "getAnnotationData";
        static final String HAS_SAME_CLASSLOADER = "hasSameClassLoader";
        static final String DECLARES_DEFAULT_METHODS = "declaresDefaultMethods";
        static final String HAS_DEFAULT_METHODS = "hasDefaultMethods";
        static final String IS_LEAF_CLASS = "isLeafClass";
        static final String GET_CONSTANT_POOL = "getConstantPool";
        static final String GET_SOURCE_FILENAME = "getSourceFileName";
        static final String ESPRESSO_SINGLE_IMPLEMENTOR = "espressoSingleImplementor";
        static final String TO_GUEST_STRING = "toGuestString";
        static final String TO_GUEST_PRIMITIVE_ARRAY = "toGuestPrimitiveArray";
        static final String CLONE_PRIMITIVE_ARRAY = "clonePrimitiveArray";
        static final String MAKE_IDENTITY_HASH_CODE = "makeIdentityHashCode";
        static final String NEW_OBJECT_ARRAY = "newObjectArray";
        static final String NEW_PRIMITIVE_ARRAY = "newPrimitiveArray";
        static final String GET_RAW_ANNOTATION_BYTES = "getRawAnnotationBytes";
        static final String HAS_ANNOTATIONS = "hasAnnotations";
        static final String GET_DECLARED_TYPES = "getDeclaredTypes";
        static final String COPY_BYTE_ARRAY = "copyByteArray";
        static final String GET_VM_FIELD = "getVMField";
        static final String GET_VM_METHOD = "getVMMethod";
        static final String GET_ENCLOSING_TYPE = "getEnclosingType";
        static final String GET_PERMITTED_SUBCLASSES = "getPermittedSubclasses";
        static final String HAS_ENCLOSING_METHOD_INFO = "hasEnclosingMethodInfo";
        static final String HAS_SIMPLE_BINARY_NAME = "hasSimpleBinaryName";
        static final String GET_TYPE_FOR_STATIC_BASE = "getTypeForStaticBase";
        static final String IS_RECORD = "isRecord";
        static final String GET_VTABLE_LENGTH = "getVTableLength";
        static final String RESOLVE_METHOD = "resolveMethod";
        static final String GET_VTABLE_INDEX_FOR_INTERFACE_METHOD = "getVtableIndexForInterfaceMethod";
        static final String RESOLVE_INVOKE_BASIC_TARGET = "resolveInvokeBasicTarget";
        static final String RESOLVE_LINK_TO_TARGET = "resolveLinkToTarget";
        static final String GET_REFLECT_FIELD = "getReflectField";
        static final String GET_REFLECT_EXECUTABLE = "getReflectExecutable";
        static final String READ_OBJECT_ARRAY_ELEMENT = "readObjectArrayElement";
        static final String GET_EXCEPTION_OBJECT = "getExceptionObject";
        static final String WRITE_FIELD = "writeField";

        @Specialization(guards = "GET_FLAGS.equals(member)")
        static int getFlags(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.getModifiers();
        }

        @Specialization(guards = "GET_NAME.equals(member)")
        static String getName(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.getType().toString();
        }

        @Specialization(guards = "GET_INSTANCE_FIELDS.equals(member)")
        static Object getInstanceFields(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return new KeysArray<>(klass.getAllDeclaredInstanceFields());
        }

        @Specialization(guards = "GET_STATIC_FIELDS.equals(member)")
        static Object getStaticFields(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return new KeysArray<>(klass.getStaticFieldTable());
        }

        @Specialization(guards = "GET_INTERFACES.equals(member)")
        static Object getInterfaces(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            ObjectKlass[] interfaces = klass.getSuperInterfaces();
            if (interfaces.length == 0) {
                return StaticObject.NULL;
            }
            return new KeysArray<>(interfaces);
        }

        /** Returns the class-file record components declared by an Espresso class. */
        @Specialization(guards = "GET_RECORD_COMPONENTS.equals(member)")
        static Object getRecordComponents(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            RecordAttribute record = klass.getAttribute(RecordAttribute.NAME, RecordAttribute.class);
            if (record == null) {
                return StaticObject.NULL;
            }
            RecordComponentInfo[] components = record.getComponents();
            RecordComponentInteropWrapper[] wrappers = new RecordComponentInteropWrapper[components.length];
            for (int i = 0; i < components.length; i++) {
                wrappers[i] = new RecordComponentInteropWrapper(components[i]);
            }
            return new KeysArray<>(wrappers);
        }

        @Specialization(guards = "LOOKUP_INSTANCE_TYPE.equals(member)")
        static Object lookupInstanceType(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary stringInterop,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary booleanInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError,
                        @Cached @Shared InlinedBranchProfile valueError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 3) {
                arityError.enter(node);
                throw ArityException.create(3, 3, arguments.length);
            }
            String type;
            try {
                type = stringInterop.asString(arguments[0]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a string as first argument");
            }
            if (type.charAt(0) != 'L' || type.charAt(type.length() - 1) != ';') {
                valueError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type descriptor as first argument (e.g., Lfoo/Bar;)");
            }
            if (!(arguments[1] instanceof ObjectKlass accessingKlass)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as second argument");
            }
            boolean resolve;
            try {
                resolve = booleanInterop.asBoolean(arguments[2]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a boolean as third argument");
            }
            EspressoContext context = EspressoContext.get(node);
            ByteSequence typeBytes = ByteSequence.create(type);
            if (!Validation.validTypeDescriptor(typeBytes, false)) {
                valueError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a valid instance type descriptor as first argument (e.g., Lfoo/Bar;)");
            }
            Symbol<Type> typeSymbol = context.getTypes().lookupValidType(typeBytes);
            if (typeSymbol == null) {
                return StaticObject.NULL;
            }
            assert !TypeSymbols.isArray(typeSymbol);
            Meta meta = context.getMeta();
            StaticObject loader = accessingKlass.getDefiningClassLoader();
            if (resolve) {
                return meta.loadKlassOrFail(typeSymbol, loader, accessingKlass.protectionDomain());
            } else {
                Klass klass = meta.getRegistries().findLoadedClass(typeSymbol, loader);
                if (klass == null) {
                    return StaticObject.NULL;
                }
                return klass;
            }
        }

        @Specialization(guards = "INITIALIZE.equals(member)")
        static Object initialize(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            klass.initialize();
            return StaticObject.NULL;
        }

        @Specialization(guards = "LINK.equals(member)")
        static Object link(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            klass.ensureLinked();
            return StaticObject.NULL;
        }

        @Specialization(guards = "IS_INITIALIZED.equals(member)")
        static boolean isInitialized(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.isInitialized();
        }

        @Specialization(guards = "IS_LINKED.equals(member)")
        static boolean isLinked(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.isLinked();
        }

        @Specialization(guards = "IS_ASSIGNABLE_FROM.equals(member)")
        static boolean isAssignableFrom(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof ObjectKlass selfKlass)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as first argument");
            }
            if (!(arguments[1] instanceof ObjectKlass otherKlass)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as second argument");
            }
            return selfKlass.isAssignableFrom(otherKlass);
        }

        @Specialization(guards = "GET_CLASS_INITIALIZER.equals(member)")
        static Object getClassInitializer(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            Method classInitializer = klass.getClassInitializer();
            if (classInitializer == null) {
                return StaticObject.NULL;
            }
            return classInitializer;
        }

        @Specialization(guards = "GET_DECLARED_METHODS.equals(member)")
        static Object getDeclaredMethods(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            Method.MethodVersion[] allMethods = klass.getDeclaredMethodVersions();
            int count = 0;
            for (Method.MethodVersion m : allMethods) {
                if (m.getName() != Names._init_ && m.getName() != Names._clinit_) {
                    count++;
                }
            }
            if (count == 0) {
                return StaticObject.NULL;
            }
            Method[] methods = new Method[count];
            int i = 0;
            for (Method.MethodVersion m : allMethods) {
                if (m.getName() != Names._init_ && m.getName() != Names._clinit_) {
                    methods[i++] = m.getMethod();
                }
            }
            return new KeysArray<>(methods);
        }

        @Specialization(guards = "GET_DECLARED_CONSTRUCTORS.equals(member)")
        static Object getDeclaredConstructors(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            Method[] methods = klass.getDeclaredConstructors();
            if (methods.length == 0) {
                return StaticObject.NULL;
            }
            return new KeysArray<>(methods);
        }

        @Specialization(guards = "GET_ALL_METHODS.equals(member)")
        static Object getAllMethods(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            Method[] methods = JVMCIUtils.getAllMethods(klass, Method[]::new, (array, i, m) -> array[i] = m);
            if (methods.length == 0) {
                return StaticObject.NULL;
            }
            return new KeysArray<>(methods);
        }

        /**
         * Gets the {@link java.lang.reflect.Field} value for the {@link Field} guest value in
         * {@code arguments[0]}.
         */
        @Specialization(guards = "GET_REFLECT_FIELD.equals(member)")
        static Object getReflectField(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            Field field = getSingleArgument(Field.class, arguments, node, typeError, arityError);
            if (field.isHidden()) {
                return StaticObject.NULL;
            }
            Meta meta = receiver.context.getMeta();
            return field.makeMirror(meta);
        }

        /**
         * Gets the {@link java.lang.reflect.Executable} value for the {@link Method} guest value in
         * {@code arguments[0]}.
         */
        @Specialization(guards = "GET_REFLECT_EXECUTABLE.equals(member)")
        static Object getReflectExecutable(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            Method method = getSingleArgument(Method.class, arguments, node, typeError, arityError);
            if (method.isClassInitializer()) {
                return StaticObject.NULL;
            }
            Meta meta = receiver.context.getMeta();
            return method.makeMirror(meta);
        }

        /**
         * Gets the {@link Field} value for the {@link java.lang.reflect.Field} guest value in
         * {@code arguments[0]}.
         */
        @Specialization(guards = "GET_VM_FIELD.equals(member)")
        static Object getVMField(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            Meta meta = receiver.context.getMeta();
            StaticObject reflectField = getSingleReflectFieldArgument(arguments, node, typeError, arityError, meta);
            return Field.getVMField(reflectField, meta);
        }

        /**
         * Gets the {@link Method} value for the {@link java.lang.reflect.Executable} guest value in
         * {@code arguments[0]}.
         */
        @Specialization(guards = "GET_VM_METHOD.equals(member)")
        static Object getVMMethod(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            return getSingleReflectMethodArgument(arguments, node, typeError, arityError);
        }

        @Specialization(guards = "GET_ENCLOSING_TYPE.equals(member)")
        static Object getEnclosingType(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            Klass enclosingType = klass.getEnclosingType();
            if (enclosingType == null) {
                return StaticObject.NULL;
            }
            return enclosingType;
        }

        @Specialization(guards = "GET_PERMITTED_SUBCLASSES.equals(member)")
        static Object getPermittedSubclasses(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            if (!klass.isSealed()) {
                return StaticObject.NULL;
            }
            char[] classes = klass.getAttribute(PermittedSubclassesAttribute.NAME, PermittedSubclassesAttribute.class).getClasses();
            ObjectKlass[] permittedSubclasses = new ObjectKlass[classes.length];
            RuntimeConstantPool pool = klass.getConstantPool();
            int nClasses = 0;
            for (int index : classes) {
                Klass permitted;
                try {
                    permitted = pool.resolvedKlassAt(klass, index);
                } catch (EspressoException e) {
                    /*
                     * Suppress and continue, matching the in-process implementation in
                     * VM.JVM_GetPermittedSubclasses, which skips permitted-subclass entries that
                     * fail resolution instead of failing the whole query.
                     */
                    continue;
                }
                if (permitted instanceof ObjectKlass permittedObjectKlass) {
                    permittedSubclasses[nClasses++] = permittedObjectKlass;
                }
            }
            if (nClasses == 0) {
                return new KeysArray<>(ObjectKlass.EMPTY_ARRAY);
            }
            if (nClasses == permittedSubclasses.length) {
                return new KeysArray<>(permittedSubclasses);
            }
            ObjectKlass[] compact = new ObjectKlass[nClasses];
            System.arraycopy(permittedSubclasses, 0, compact, 0, nClasses);
            return new KeysArray<>(compact);
        }

        @Specialization(guards = "HAS_ENCLOSING_METHOD_INFO.equals(member)")
        static boolean hasEnclosingMethodInfo(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.getEnclosingMethod() != null;
        }

        @Specialization(guards = "HAS_SIMPLE_BINARY_NAME.equals(member)")
        static boolean hasSimpleBinaryName(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.getSimpleBinaryName() != null;
        }

        // This would be less awkward if we could return Klass as non-statics JVMCI object like
        // field and method
        @Specialization(guards = "GET_ANNOTATION_DATA.equals(member)")
        static Object getAnnotationData(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            byte[] data = null;
            if (arguments[0] instanceof ObjectKlass klass) {
                Attribute annotations = klass.getAttribute(ParserNames.RuntimeVisibleAnnotations);
                if (annotations != null) {
                    data = annotations.getData();
                }
            } else if (arguments[0] instanceof Method method) {
                Attribute annotations = method.getAttribute(ParserNames.RuntimeVisibleAnnotations);
                if (annotations != null) {
                    data = annotations.getData();
                }
            } else if (arguments[0] instanceof Field field) {
                Attribute annotations = field.getAttribute(ParserNames.RuntimeVisibleAnnotations);
                if (annotations != null) {
                    data = annotations.getData();
                }
            } else {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type, a method, or a field as first argument");
            }
            if (data == null) {
                return StaticObject.NULL;
            }
            // TODO should byte[] also support the buffer messages?
            return EspressoContext.get(node).getMeta().java_nio_ByteBuffer_wrap.invokeDirectStatic(StaticObject.wrap(data, EspressoContext.get(node).getMeta()));
        }

        @Specialization(guards = "HAS_SAME_CLASSLOADER.equals(member)")
        static boolean hasSameClassLoader(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof ObjectKlass klass1)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as first argument");
            }
            if (!(arguments[1] instanceof ObjectKlass klass2)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as second argument");
            }
            return klass1.getDefiningClassLoader() == klass2.getDefiningClassLoader();
        }

        @Specialization(guards = "DECLARES_DEFAULT_METHODS.equals(member)")
        static boolean declaresDefaultMethods(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.hasDeclaredDefaultMethods();
        }

        @Specialization(guards = "HAS_DEFAULT_METHODS.equals(member)")
        static boolean hasDefaultMethods(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.hasDefaultMethods();
        }

        @Specialization(guards = "IS_LEAF_CLASS.equals(member)")
        static boolean isLeafClass(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            EspressoContext context = EspressoContext.get(node);
            return context.getClassHierarchyOracle().isLeafKlass(klass).isValid();
        }

        @Specialization(guards = "GET_CONSTANT_POOL.equals(member)")
        static Object getConstantPool(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return new InteropConstantPoolWrapper(klass.getConstantPool());
        }

        @Specialization(guards = "GET_SOURCE_FILENAME.equals(member)")
        static Object getSourceFileName(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.getSourceFile();
        }

        @Specialization(guards = "ESPRESSO_SINGLE_IMPLEMENTOR.equals(member)")
        static Object espressoSingleImplementor(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            EspressoContext context = EspressoContext.get(node);
            ObjectKlass result = context.getClassHierarchyOracle().readSingleImplementor(klass).get();
            if (result == null) {
                return StaticObject.NULL;
            }
            return result;
        }

        @Specialization(guards = "TO_GUEST_STRING.equals(member)")
        static Object toGuestString(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary stringInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            try {
                String string = stringInterop.asString(arguments[0]);
                EspressoContext context = EspressoContext.get(node);
                return context.getMeta().toGuestString(string);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a string");
            }
        }

        /**
         * Converts a host primitive array (or foreign array-like object) to a guest Espresso
         * primitive array of the requested {@link JavaKind}.
         * <p>
         * The specialization first tries a host-object fast path and falls back to element-wise
         * interop copying when host-object access is unavailable (for example after
         * {@link HeapIsolationException}).
         */
        @Specialization(guards = "TO_GUEST_PRIMITIVE_ARRAY.equals(member)")
        static Object toGuestPrimitiveArray(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary intInterop,
                        @CachedLibrary(limit = "1") @Exclusive InteropLibrary hostInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError,
                        @Cached @Shared InlinedConditionProfile hostObjectProfile) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            int typeChar;
            try {
                typeChar = intInterop.asInt(arguments[0]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a primitive JavaKind type char as an int as first argument (not an int)");
            }
            JavaKind elementKind = JavaKind.fromPrimitiveOrVoidTypeCharOrNull((char) typeChar);
            if (elementKind == null || !elementKind.isPrimitive() || elementKind == JavaKind.Void) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a primitive JavaKind type char as an int as first argument (not a valid type char or kind)");
            }
            Object argument = arguments[1];
            EspressoLanguage language = EspressoLanguage.get(node);
            Object hostArray = null;
            if (hostObjectProfile.profile(node, hostInterop.isHostObject(argument))) {
                try {
                    Object hostObject = hostInterop.asHostObject(argument);
                    /* Fast path: we can directly reuse host primitive array storage semantics. */
                    if (hostObject != null && hostObject.getClass().isArray() && hostObject.getClass().getComponentType().isPrimitive()) {
                        hostArray = hostObject;
                    }
                } catch (UnsupportedMessageException e) {
                    throw CompilerDirectives.shouldNotReachHere(e);
                } catch (HeapIsolationException e) {
                    /*
                     * Heap isolation intentionally blocks direct host-object access; continue with
                     * interop element reads below.
                     */
                }
            }

            if (hostArray != null) {
                JavaKind actualKind = JavaKind.fromPrimitiveOrVoidTypeCharOrNull(hostArray.getClass().getName().charAt(1));
                if (actualKind != elementKind) {
                    typeError.enter(node);
                    throw UnsupportedTypeException.create(arguments, "Expected a host primitive array argument with matching element kind.");
                }
                Meta meta = EspressoContext.get(node).getMeta();
                if (hostArray instanceof boolean[]) {
                    /*
                     * Espresso represents boolean[] payload as bytes; copy raw bytes into the guest
                     * boolean backing store while preserving boolean array type.
                     */
                    int length = Array.getLength(hostArray);
                    StaticObject guestArray = meta._boolean.allocatePrimitiveArray(length);
                    Object unwrappedArray = guestArray.unwrap(language);
                    Unsafe unsafe = UnsafeAccess.get();
                    long sourceBaseOffset = unsafe.arrayBaseOffset(hostArray.getClass());
                    long targetBaseOffset = unsafe.arrayBaseOffset(unwrappedArray.getClass());
                    long bytes = (long) length * unsafe.arrayIndexScale(hostArray.getClass());
                    unsafe.copyMemory(hostArray, sourceBaseOffset, unwrappedArray, targetBaseOffset, bytes);
                    return guestArray;
                }
                PrimitiveKlass componentClass = getPrimitiveKlassForKind(elementKind, meta);
                return StaticObject.createArray(componentClass.getArrayKlass(), hostArray, EspressoContext.get(node));
            }

            if (!hostInterop.hasArrayElements(argument)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a host primitive array argument as second argument.");
            }
            int length;
            try {
                length = Math.toIntExact(hostInterop.getArraySize(argument));
            } catch (UnsupportedMessageException e) {
                throw CompilerDirectives.shouldNotReachHere(e);
            }
            Meta meta = EspressoContext.get(node).getMeta();
            StaticObject guestArray = getPrimitiveKlassForKind(elementKind, meta).allocatePrimitiveArray(length);
            Object unwrappedArray = guestArray.unwrap(language);
            for (int i = 0; i < length; i++) {
                try {
                    Object element = hostInterop.readArrayElement(argument, i);
                    if (elementKind == JavaKind.Boolean) {
                        /*
                         * Normalize boolean values to Espresso's byte-backed representation before
                         * the generic array write.
                         */
                        element = (byte) ((boolean) element ? 1 : 0);
                    }
                    Array.set(unwrappedArray, i, element);
                } catch (IllegalArgumentException | ClassCastException e) {
                    typeError.enter(node);
                    throw UnsupportedTypeException.create(arguments, "Expected a host primitive array argument with matching element kind.");
                } catch (UnsupportedMessageException | InvalidArrayIndexException e) {
                    throw UnsupportedTypeException.create(arguments, "Expected a foreign primitive array");
                }
            }
            return guestArray;
        }

        /**
         * Clones an Espresso primitive array and returns a new guest array with independent
         * storage.
         * <p>
         * This helper is intentionally restricted to primitive arrays for now.
         */
        @Specialization(guards = "CLONE_PRIMITIVE_ARRAY.equals(member)")
        static Object clonePrimitiveArray(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            EspressoLanguage language = EspressoLanguage.get(node);
            assert language.isExternalJVMCIEnabled();
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject sourceArray) || !sourceArray.isArray()) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a primitive array as the argument.");
            }
            Object sourceStorage = sourceArray.unwrap(language);
            /* Guard against object arrays: primitive clone API only accepts primitive storage. */
            if (!sourceStorage.getClass().getComponentType().isPrimitive()) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a primitive array as the argument.");
            }
            /* cloneWrappedArray duplicates underlying storage, so source and clone do not alias. */
            Object clonedStorage = sourceArray.cloneWrappedArray(language);
            return StaticObject.createArray((ArrayKlass) sourceArray.getKlass(), clonedStorage, EspressoContext.get(node));
        }

        @Specialization(guards = "MAKE_IDENTITY_HASH_CODE.equals(member)")
        static Object makeIdentityHashCode(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary intInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject o)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso object as first argument");
            }
            int requestedValue;
            try {
                requestedValue = intInterop.asInt(arguments[1]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an int as second argument");
            }
            Meta meta = EspressoContext.get(node).getMeta();
            return Target_org_graalvm_continuations_IdentityHashCodes.setHashCode(o, requestedValue, meta, meta.getLanguage());
        }

        @Specialization(guards = "NEW_OBJECT_ARRAY.equals(member)")
        static Object newObjectArray(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary intInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 3) {
                arityError.enter(node);
                throw ArityException.create(3, 3, arguments.length);
            }
            if (!(arguments[0] instanceof ObjectKlass elementKlass)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso object class as first argument");
            }
            int dimensions;
            try {
                dimensions = intInterop.asInt(arguments[1]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an int as second argument");
            }
            int length;
            try {
                length = intInterop.asInt(arguments[2]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an int as third argument");
            }
            assert dimensions > 0;
            return elementKlass.getArrayKlass(dimensions).getComponentType().allocateReferenceArray(length);
        }

        @Specialization(guards = "NEW_PRIMITIVE_ARRAY.equals(member)")
        static Object newPrimitiveArray(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary intInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 3) {
                arityError.enter(node);
                throw ArityException.create(3, 3, arguments.length);
            }
            int typeChar;
            try {
                typeChar = intInterop.asInt(arguments[0]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a primitive JavaKind type char as an int as first argument (not an int)");
            }
            JavaKind javaKind = JavaKind.fromPrimitiveOrVoidTypeCharOrNull((char) typeChar);
            if (javaKind == null || !javaKind.isPrimitive() || javaKind == JavaKind.Void) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a primitive JavaKind type char as an int as first argument (not a valid type char or kind)");
            }
            int dimensions;
            try {
                dimensions = intInterop.asInt(arguments[1]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an int as second argument");
            }
            int length;
            try {
                length = intInterop.asInt(arguments[2]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an int as third argument");
            }
            Meta meta = EspressoContext.get(node).getMeta();
            PrimitiveKlass elementType = getPrimitiveKlassForKind(javaKind, meta);
            assert dimensions > 0;
            if (dimensions > 1) {
                return elementType.getArrayKlass(dimensions).getComponentType().allocateReferenceArray(length);
            } else {
                return elementType.allocatePrimitiveArray(length);
            }
        }

        @Specialization(guards = "GET_RAW_ANNOTATION_BYTES.equals(member)")
        static Object getRawAnnotationBytes(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary intInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof AttributedElement element)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso klass, method, field, or record component as first argument");
            }
            int category;
            try {
                category = intInterop.asInt(arguments[1]);
            } catch (UnsupportedMessageException e) {
                throw UnsupportedTypeException.create(arguments, "Expected an int as second argument");
            }
            byte[] bytes = JVMCIUtils.getRawAnnotationBytes(element, category, EspressoContext.get(node).getMeta());
            if (bytes == null) {
                return StaticObject.NULL;
            }
            return new TruffleReadOnlyBytes(bytes);
        }

        @Specialization(guards = "HAS_ANNOTATIONS.equals(member)")
        static boolean hasAnnotations(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            if (!(arguments[0] instanceof AttributedElement element)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso klass, method, or field as first argument");
            }
            return JVMCIUtils.getRawAnnotationBytes(element, JVMCIUtils.DECLARED_ANNOTATIONS, EspressoContext.get(node).getMeta()) != null;
        }

        @Specialization(guards = "GET_DECLARED_TYPES.equals(member)")
        static Object getDeclaredTypes(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            List<Klass> declaredClasses = klass.getDeclaredClasses();
            if (declaredClasses.isEmpty()) {
                return StaticObject.NULL;
            }
            ObjectKlass[] interfaces = new ObjectKlass[declaredClasses.size()];
            for (int i = 0; i < interfaces.length; i++) {
                interfaces[i] = (ObjectKlass) declaredClasses.get(i);
            }
            return new KeysArray<>(interfaces);
        }

        @Specialization(guards = "COPY_BYTE_ARRAY.equals(member)")
        static Object copyByteArray(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Exclusive InteropLibrary byteArrayInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError,
                        @Cached @Shared InlinedConditionProfile hostObjectProfile) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            EspressoLanguage language = EspressoLanguage.get(node);
            assert language.isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject src)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso object (byte[]) as first argument");
            }
            Meta meta = EspressoContext.get(node).getMeta();
            if (src.getKlass() != meta._byte_array) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso byte[] as first argument");
            }
            byte[] srcHostArray = (byte[]) src.unwrap(language);
            Object destObject = arguments[1];
            byte[] destHostArray = null;
            if (hostObjectProfile.profile(node, byteArrayInterop.isHostObject(destObject))) {
                try {
                    Object destHostObject = byteArrayInterop.asHostObject(destObject);
                    try {
                        destHostArray = (byte[]) destHostObject;
                    } catch (ClassCastException e) {
                        typeError.enter(node);
                        throw UnsupportedTypeException.create(arguments, "Expected a byte[] as second argument");
                    }
                } catch (UnsupportedMessageException e) {
                    throw CompilerDirectives.shouldNotReachHere(e);
                } catch (HeapIsolationException e) {
                    // fall back to slow copy
                }
            }
            if (destHostArray != null) {
                int length = Math.min(destHostArray.length, srcHostArray.length);
                System.arraycopy(srcHostArray, 0, destHostArray, 0, length);
            } else if (byteArrayInterop.hasArrayElements(destObject)) {
                int destSize;
                try {
                    destSize = (int) (byteArrayInterop.getArraySize(destObject) & 0xffff_ffffL);
                } catch (UnsupportedMessageException e) {
                    throw CompilerDirectives.shouldNotReachHere(e);
                }
                int length = Math.min(destSize, srcHostArray.length);
                for (int i = 0; i < length; i++) {
                    try {
                        byteArrayInterop.writeArrayElement(destObject, i, srcHostArray[i]);
                    } catch (UnsupportedMessageException | InvalidArrayIndexException e) {
                        throw UnsupportedTypeException.create(arguments, "Expected a byte[] as second argument", e);
                    }
                }
            } else {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a byte[] as second argument");
            }
            return StaticObject.NULL;
        }

        @Specialization(guards = "GET_TYPE_FOR_STATIC_BASE.equals(member)")
        static Object getTypeForStaticBase(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject staticBase)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an espresso object");
            }
            if (!staticBase.isStaticStorage()) {
                return StaticObject.NULL;
            }
            return staticBase.getKlass();
        }

        @Specialization(guards = "IS_RECORD.equals(member)")
        static boolean isRecord(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            return klass.isRecord();
        }

        @Specialization(guards = "GET_VTABLE_LENGTH.equals(member)")
        static int getVTableLength(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            ObjectKlass klass = getSingleKlassArgument(arguments, node, typeError, arityError);
            if (klass.isInterface()) {
                return 0;
            }
            return klass.getVTable().length;
        }

        @Specialization(guards = "RESOLVE_METHOD.equals(member)")
        static Object resolveMethod(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 3) {
                arityError.enter(node);
                throw ArityException.create(3, 3, arguments.length);
            }
            if (!(arguments[0] instanceof ObjectKlass receiverType)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as first argument");
            }
            if (!(arguments[1] instanceof Method method)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a method as second argument");
            }
            if (!(arguments[2] instanceof ObjectKlass callerType)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as third argument");
            }
            Method resolved = JVMCIUtils.resolveMethod(receiverType, method, callerType);
            if (resolved == null) {
                return StaticObject.NULL;
            }
            return resolved.identity();
        }

        @Specialization(guards = "GET_VTABLE_INDEX_FOR_INTERFACE_METHOD.equals(member)")
        static int getVtableIndexForInterfaceMethod(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof Method method)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a method as first argument");
            }
            if (!(arguments[1] instanceof ObjectKlass klass)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an instance type as second argument");
            }
            return JVMCIUtils.getVtableIndexForInterfaceMethod(method, klass);
        }

        @Specialization(guards = "RESOLVE_INVOKE_BASIC_TARGET.equals(member)")
        static Object resolveInvokeBasicTarget(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary booleanInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject methodHandle)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an object as first argument");
            }
            boolean forceBytecodeGeneration;
            try {
                forceBytecodeGeneration = booleanInterop.asBoolean(arguments[1]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a boolean as second argument");
            }
            Meta meta = EspressoContext.get(node).getMeta();
            Method method = JVMCIUtils.resolveInvokeBasicTarget(methodHandle, forceBytecodeGeneration, meta);
            if (method == null) {
                return StaticObject.NULL;
            }
            return method;
        }

        @Specialization(guards = "RESOLVE_LINK_TO_TARGET.equals(member)")
        static Object resolveLinkToTarget(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject memberName)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an object as first argument");
            }
            Meta meta = EspressoContext.get(node).getMeta();
            if (!InterpreterToVM.instanceOf(memberName, meta.java_lang_invoke_MemberName)) {
                return "Constant is not a MemberName";
            }
            Method method = (Method) meta.java_lang_invoke_MemberName_0vmTarget.getHiddenObject(memberName);
            if (method == null) {
                return StaticObject.NULL;
            }
            return method;
        }

        @Specialization(guards = "READ_OBJECT_ARRAY_ELEMENT.equals(member)")
        static Object readObjectArrayElement(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @CachedLibrary(limit = "1") @Shared InteropLibrary intInterop,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError,
                        @Cached @Shared InlinedBranchProfile indexError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            EspressoLanguage language = EspressoLanguage.get(node);
            assert language.isExternalJVMCIEnabled();
            if (arguments.length != 2) {
                arityError.enter(node);
                throw ArityException.create(2, 2, arguments.length);
            }
            if (!(arguments[0] instanceof StaticObject staticObject && staticObject.isArray())) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an array as first argument");
            }
            int index;
            try {
                index = intInterop.asInt(arguments[1]);
            } catch (UnsupportedMessageException e) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected an integer as second argument");
            }
            if (index < 0 || index >= staticObject.length(language)) {
                indexError.enter(node);
                throw EspressoContext.get(node).getMeta().throwArrayIndexOutOfBounds(index, staticObject.length(language));
            }
            return staticObject.<StaticObject[]> unwrap(language)[index];
        }

        @Specialization(guards = "GET_EXCEPTION_OBJECT.equals(member)")
        static Object getExceptionObject(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Shared InlinedBranchProfile typeError,
                        @Cached @Shared InlinedBranchProfile arityError) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            if (arguments[0] instanceof EspressoException exception) {
                return exception.getGuestException();
            }
            if (arguments[0] instanceof StaticObject exception) {
                Meta meta = EspressoContext.get(node).getMeta();
                if (!InterpreterToVM.instanceOf(exception, meta.java_lang_Throwable)) {
                    typeError.enter(node);
                    throw UnsupportedTypeException.create(arguments, "Expected an guest object of type Throwable");
                }
                return exception;
            }
            typeError.enter(node);
            throw UnsupportedTypeException.create(arguments, "Expected an EspressoException or a guest object of type Throwable");
        }

        @Fallback
        @SuppressWarnings("unused")
        static Object doUnknown(JVMCIInteropHelper receiver, String member, Object[] arguments) throws UnknownIdentifierException {
            throw UnknownIdentifierException.create(member);
        }

        private static <T> T getSingleArgument(Class<T> type, Object[] arguments, Node node, InlinedBranchProfile typeError, InlinedBranchProfile arityError)
                        throws ArityException, UnsupportedTypeException {
            assert EspressoLanguage.get(node).isExternalJVMCIEnabled();
            if (arguments.length != 1) {
                arityError.enter(node);
                throw ArityException.create(1, 1, arguments.length);
            }
            if (!type.isInstance(arguments[0])) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, concat("Expected a ", type.getName(), " as first argument"));
            }
            return type.cast(arguments[0]);
        }

        /**
         * TruffleFeature requires that string concatenation is behind a TruffleBoundary.
         */
        @TruffleBoundary
        private static String concat(String... args) {
            return String.join("", args);
        }

        private static ObjectKlass getSingleKlassArgument(Object[] arguments, Node node, InlinedBranchProfile typeError, InlinedBranchProfile arityError)
                        throws ArityException, UnsupportedTypeException {
            return getSingleArgument(ObjectKlass.class, arguments, node, typeError, arityError);
        }

        private static StaticObject getSingleReflectFieldArgument(Object[] arguments, Node node, InlinedBranchProfile typeError, InlinedBranchProfile arityError, Meta meta)
                        throws ArityException, UnsupportedTypeException {
            StaticObject reflectField = getSingleArgument(StaticObject.class, arguments, node, typeError, arityError);
            if (!meta.java_lang_reflect_Field.isAssignableFrom(reflectField.getKlass())) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a java.lang.reflect.Field object");
            }
            return reflectField;
        }

        private static Method getSingleReflectMethodArgument(Object[] arguments, Node node, InlinedBranchProfile typeError, InlinedBranchProfile arityError)
                        throws ArityException, UnsupportedTypeException {
            StaticObject reflectExecutable = getSingleArgument(StaticObject.class, arguments, node, typeError, arityError);
            EspressoContext context = EspressoContext.get(node);
            Meta meta = context.getMeta();
            Klass reflectExecutableKlass = reflectExecutable.getKlass();
            if (meta.java_lang_reflect_Method.isAssignableFrom(reflectExecutableKlass)) {
                return Method.getVMMethod(reflectExecutable, meta);
            }
            if (meta.java_lang_reflect_Constructor.isAssignableFrom(reflectExecutableKlass)) {
                return Method.getVMMethodForConstructor(reflectExecutable, meta);
            }
            typeError.enter(node);
            throw UnsupportedTypeException.create(arguments, "Expected a java.lang.reflect.Executable object");
        }

        @Specialization(guards = "WRITE_FIELD.equals(member)")
        static Object writeField(JVMCIInteropHelper receiver, @SuppressWarnings("unused") String member, Object[] arguments,
                        @Bind Node node,
                        @Cached @Exclusive InlinedBranchProfile typeError,
                        @Cached @Exclusive InlinedBranchProfile arityError,
                        @Cached @Exclusive InlinedConditionProfile isStatic) throws ArityException, UnsupportedTypeException {
            assert receiver != null;
            if (arguments.length != 3) {
                arityError.enter(node);
                throw ArityException.create(3, 3, arguments.length);
            }
            if (!(arguments[0] instanceof Field field)) {
                typeError.enter(node);
                throw UnsupportedTypeException.create(arguments, "Expected a com.oracle.truffle.espresso.impl.Field");
            }
            StaticObject receiverObj;
            Object valueObj = arguments[2];

            if (isStatic.profile(node, field.isStatic())) {
                receiverObj = field.getDeclaringKlass().tryInitializeAndGetStatics();
            } else {
                if (arguments[1] instanceof StaticObject so) {
                    if (!field.getDeclaringKlass().isAssignableFrom(so.getKlass())) {
                        typeError.enter(node);
                        throw UnsupportedTypeException.create(arguments, concat("Expected receiver of type ", field.getDeclaringKlass().getJavaName()));
                    }
                    receiverObj = so;
                } else {
                    typeError.enter(node);
                    throw UnsupportedTypeException.create(arguments, "Expected a com.oracle.truffle.espresso.runtime.staticobject.StaticObject receiver");
                }
            }
            switch (field.getKind()) {
                case Boolean -> field.setBoolean(receiverObj, (boolean) valueObj);
                case Byte -> field.setByte(receiverObj, (byte) valueObj);
                case Char -> field.setChar(receiverObj, (char) valueObj);
                case Short -> field.setShort(receiverObj, (short) valueObj);
                case Int -> field.setInt(receiverObj, (int) valueObj);
                case Long -> field.setLong(receiverObj, (long) valueObj);
                case Float -> field.setFloat(receiverObj, (float) valueObj);
                case Double -> field.setDouble(receiverObj, (double) valueObj);
                case Object -> {
                    if (!(valueObj instanceof StaticObject valueStaticObject)) {
                        typeError.enter(node);
                        throw UnsupportedTypeException.create(arguments, "Expected a com.oracle.truffle.espresso.runtime.staticobject.StaticObject value");
                    }
                    var fieldType = field.resolveTypeKlass();
                    // interface fields can contain any object
                    if (!fieldType.isInterface() && !fieldType.isAssignableFrom(valueStaticObject.getKlass())) {
                        typeError.enter(node);
                        throw UnsupportedTypeException.create(arguments, concat("Expected object of type ", fieldType.getJavaName()));
                    }
                    field.setObject(receiverObj, valueObj);
                }
                default -> {
                    CompilerDirectives.transferToInterpreterAndInvalidate();
                    throw EspressoError.shouldNotReachHere();
                }
            }
            return receiverObj;
        }
    }

    /**
     * Maps a primitive {@link JavaKind} to its Espresso primitive klass descriptor.
     */
    private static PrimitiveKlass getPrimitiveKlassForKind(JavaKind javaKind, Meta meta) {
        return switch (javaKind) {
            case Boolean -> meta._boolean;
            case Byte -> meta._byte;
            case Char -> meta._char;
            case Short -> meta._short;
            case Int -> meta._int;
            case Long -> meta._long;
            case Double -> meta._double;
            case Float -> meta._float;
            default -> {
                CompilerDirectives.transferToInterpreterAndInvalidate();
                throw EspressoError.shouldNotReachHere(javaKind.toString());
            }
        };
    }

    @ExportMessage
    @TruffleBoundary
    @SuppressWarnings("static-method")
    public boolean isMemberInvocable(String member) {
        return ALL_MEMBERS_SET.contains(member);
    }

    @ExportMessage
    @SuppressWarnings("static-method")
    public boolean hasMembers() {
        return true;
    }

    @ExportMessage
    @SuppressWarnings("static-method")
    public Object getMembers(@SuppressWarnings("unused") boolean includeInternal) {
        return ALL_MEMBERS;
    }
}
