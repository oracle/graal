/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
package org.graalvm.nativebridge;

import java.util.ArrayList;
import java.util.List;

import org.graalvm.nativebridge.ForeignException.ExceptionKind;

/**
 * Provides utility methods for merging stack traces for Panama isolates. Transition frames are
 * matched by convention: a {@code PanamaEndPoint} class has a corresponding
 * {@code PanamaStartPoint} class
 * with the same enclosing class and method name.
 */
final class PanamaIsolateStack {

    private static final String PANAMA_ISOLATE_ACCESS_END_POINT = "org.graalvm.nativebridge.PanamaIsolateAccess$EndPoint";
    private static final String PANAMA_HOST_ACCESS_END_POINT = "org.graalvm.nativebridge.PanamaHostAccess$EndPoint";
    private static final String SET_HOST_PENDING_EXCEPTION = "setHostPendingException";
    private static final String SET_ISOLATE_PENDING_EXCEPTION = "setIsolatePendingException";
    private static final String END_POINT_SUFFIX = "PanamaEndPoint";
    private static final String START_POINT_SUFFIX = "PanamaStartPoint";

    private PanamaIsolateStack() {
    }

    /**
     * Merges {@code host} and {@code isolate} stack traces respecting Panama isolate transition
     * boundaries.
     */
    static StackTraceElement[] mergeStackTraces(StackTraceElement[] host, StackTraceElement[] isolate,
                    @SuppressWarnings("unused") ExceptionKind exceptionKind, boolean originatedInHost) {
        StackTraceElement[] originatingStack = originatedInHost ? host : isolate;
        if (containsMatchedTransition(originatingStack)) {
            // Already merged.
            return originatingStack;
        }

        List<StackTraceElement> merged = new ArrayList<>(host.length + isolate.length);
        int hostIndex = 0;
        int isolateIndex = 0;
        boolean useHostStack = originatedInHost;
        while (hostIndex < host.length || isolateIndex < isolate.length) {
            StackTraceElement[] currentStack = useHostStack ? host : isolate;
            int currentIndex = useHostStack ? hostIndex : isolateIndex;
            int endPointIndex = findEndPoint(currentStack, currentIndex);
            if (endPointIndex == -1) {
                appendRange(merged, currentStack, currentIndex, currentStack.length);
                break;
            }

            StackTraceElement endPoint = currentStack[endPointIndex];
            StackTraceElement[] otherStack = useHostStack ? isolate : host;
            int otherIndex = useHostStack ? isolateIndex : hostIndex;
            int startPointIndex = findMatchingStartPoint(otherStack, otherIndex, endPoint);
            if (startPointIndex == -1) {
                if (merged.isEmpty()) {
                    // No transition could be matched. Preserve both traces rather than dropping
                    // potentially useful frames.
                    appendRange(merged, currentStack, currentIndex, currentStack.length);
                    appendRange(merged, otherStack, otherIndex, otherStack.length);
                } else {
                    appendRange(merged, currentStack, currentIndex, currentStack.length);
                }
                break;
            }

            appendRange(merged, currentStack, currentIndex, endPointIndex + 1);
            if (useHostStack) {
                hostIndex = endPointIndex + 1;
                isolateIndex = startPointIndex;
            } else {
                isolateIndex = endPointIndex + 1;
                hostIndex = startPointIndex;
            }
            useHostStack = !useHostStack;
        }
        return merged.toArray(StackTraceElement[]::new);
    }

    private static int findEndPoint(StackTraceElement[] stack, int startIndex) {
        for (int i = startIndex; i < stack.length; i++) {
            if (isTransitionEndPoint(stack[i])) {
                return i;
            }
        }
        return -1;
    }

    private static int findMatchingStartPoint(StackTraceElement[] stack, int startIndex, StackTraceElement endPoint) {
        String startPointClass = matchingStartPointClass(endPoint.getClassName());
        String methodName = normalizeMethodName(endPoint.getMethodName());
        for (int i = startIndex; i < stack.length; i++) {
            StackTraceElement candidate = stack[i];
            if (startPointClass.equals(candidate.getClassName()) && methodName.equals(normalizeMethodName(candidate.getMethodName()))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean containsMatchedTransition(StackTraceElement[] stack) {
        for (int i = 0; i < stack.length; i++) {
            StackTraceElement endPoint = stack[i];
            if (isTransitionEndPoint(endPoint) && findMatchingStartPoint(stack, 0, endPoint) != -1) {
                return true;
            }
        }
        return false;
    }

    private static boolean isTransitionEndPoint(StackTraceElement frame) {
        return frame.getClassName().endsWith(END_POINT_SUFFIX);
    }

    private static String matchingStartPointClass(String endPointClass) {
        return endPointClass.substring(0, endPointClass.length() - END_POINT_SUFFIX.length()) + START_POINT_SUFFIX;
    }

    /**
     * Generated end point methods use a numeric suffix to disambiguate overloads, while the start
     * point retains the original method name.
     */
    private static String normalizeMethodName(String methodName) {
        int separator = methodName.lastIndexOf('$');
        if (separator == -1 || separator == methodName.length() - 1) {
            return methodName;
        }
        for (int i = separator + 1; i < methodName.length(); i++) {
            if (!Character.isDigit(methodName.charAt(i))) {
                return methodName;
            }
        }
        return methodName.substring(0, separator);
    }

    private static void appendRange(List<StackTraceElement> target, StackTraceElement[] source, int startIndex, int endIndex) {
        for (int i = startIndex; i < endIndex; i++) {
            StackTraceElement frame = source[i];
            if (!isExceptionTransferFrame(frame)) {
                target.add(frame);
            }
        }
    }

    private static boolean isExceptionTransferFrame(StackTraceElement frame) {
        String className = frame.getClassName();
        String methodName = frame.getMethodName();
        return PANAMA_ISOLATE_ACCESS_END_POINT.equals(className) && SET_HOST_PENDING_EXCEPTION.equals(methodName) ||
                        PANAMA_HOST_ACCESS_END_POINT.equals(className) && SET_ISOLATE_PENDING_EXCEPTION.equals(methodName);
    }
}
