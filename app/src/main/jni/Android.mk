LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := pagecache
LOCAL_SRC_FILES := pagecache.c
include $(BUILD_SHARED_LIBRARY)
