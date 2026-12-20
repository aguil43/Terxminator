LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := terxpty
LOCAL_SRC_FILES := pty.c
LOCAL_CFLAGS := -std=gnu11 -Wall -Wextra -Werror
include $(BUILD_SHARED_LIBRARY)
