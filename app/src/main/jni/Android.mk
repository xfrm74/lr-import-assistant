LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := usbreset
LOCAL_SRC_FILES := usbreset.c
include $(BUILD_SHARED_LIBRARY)
