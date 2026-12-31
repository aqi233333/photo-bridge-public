package com.photobridge.ptp

object PtpConstants {
    const val CONTAINER_CMD = 1
    const val CONTAINER_DATA = 2
    const val CONTAINER_RESP = 3
    const val CONTAINER_EVENT = 4

    const val OP_GET_DEVICE_INFO = 0x1001
    const val OP_OPEN_SESSION = 0x1002
    const val OP_CLOSE_SESSION = 0x1003
    const val OP_GET_STORAGE_IDS = 0x1004
    const val OP_GET_STORAGE_INFO = 0x1005
    const val OP_GET_NUM_OBJECTS = 0x1006
    const val OP_GET_OBJECT_HANDLES = 0x1007
    const val OP_GET_OBJECT_INFO = 0x1008
    const val OP_GET_OBJECT = 0x1009
    const val OP_GET_THUMB = 0x100A
    const val OP_DELETE_OBJECT = 0x100B
    const val OP_INITIATE_CAPTURE = 0x100E
    const val OP_GET_DEVICE_PROP_DESC = 0x1014
    const val OP_GET_DEVICE_PROP_VALUE = 0x1015
    const val OP_SET_DEVICE_PROP_VALUE = 0x1016
    const val OP_TERMINATE_OPEN_CAPTURE = 0x1018
    const val OP_GET_PARTIAL_OBJECT = 0x101B
    const val OP_INITIATE_OPEN_CAPTURE = 0x101C

    const val MTP_GET_OBJECT_PROPS_SUPPORTED = 0x9801
    const val MTP_GET_OBJECT_PROP_DESC = 0x9802
    const val MTP_GET_OBJECT_PROP_VALUE = 0x9803
    const val MTP_GET_OBJ_PROP_LIST = 0x9805

    const val NK_CHANGE_CAMERA_MODE = 0x90C2
    const val NK_GET_EVENT = 0x90C7
    const val NK_DEVICE_READY = 0x90C8
    const val NK_INITIATE_CAPTURE_REC_IN_SDRAM = 0x90C0
    const val NK_AF_AND_CAPTURE_IN_SDRAM = 0x90CB
    const val NK_GET_LIVE_VIEW_IMAGE = 0x9203
    const val NK_START_LIVE_VIEW = 0x9201
    const val NK_END_LIVE_VIEW = 0x9202
    const val NK_INITIATE_CAPTURE_REC_IN_MEDIA = 0x9207
    const val NK_CHANGE_APPLICATION_MODE = 0x9435
    const val NK_PROP_RECORDING_MEDIA = 0xD10B
    const val NK_PROP_LIVE_VIEW_STATUS = 0xD1A2
    const val NK_PROP_LIVE_VIEW_PROHIBIT_CONDITION = 0xD1A4

    const val CANON_GET_STORAGE_IDS = 0x9101
    const val CANON_GET_STORAGE_INFO = 0x9102
    const val CANON_GET_OBJECT_INFO = 0x9103
    const val CANON_GET_OBJECT = 0x9104
    const val CANON_GET_PARTIAL_OBJECT = 0x9107
    const val CANON_GET_OBJECT_INFO_EX = 0x9109
    const val CANON_REMOTE_RELEASE = 0x910F
    const val CANON_SET_DEVICE_PROP_VALUE_EX = 0x9110
    const val CANON_SET_REMOTE_MODE = 0x9114
    const val CANON_SET_EVENT_MODE = 0x9115
    const val CANON_GET_EVENT = 0x9116
    const val CANON_TRANSFER_COMPLETE = 0x9117
    const val CANON_PC_HDD_CAPACITY = 0x911A
    const val CANON_KEEP_DEVICE_ON = 0x911D
    const val CANON_REQUEST_DEVICE_PROP_VALUE = 0x9127
    const val CANON_REMOTE_RELEASE_ON = 0x9128
    const val CANON_REMOTE_RELEASE_OFF = 0x9129
    const val CANON_SET_REQUEST_OLC_INFO_GROUP = 0x913D
    const val CANON_INITIATE_VIEWFINDER = 0x9151
    const val CANON_TERMINATE_VIEWFINDER = 0x9152
    const val CANON_GET_VIEWFINDER_DATA = 0x9153
    const val CANON_DO_AF = 0x9154
    const val CANON_AF_CANCEL = 0x9160
    const val CANON_PROP_EVF_OUTPUT_DEVICE = 0xD1B0
    const val CANON_PROP_EVF_MODE = 0xD1B1

    const val FUJI_GET_CAPTURE_PREVIEW = 0x9022
    const val FUJI_SET_FOCUS_POINT = 0x9026
    const val FUJI_RESET_FOCUS_POINT = 0x9027
    const val FUJI_GET_DEVICE_INFO = 0x902B
    const val FUJI_SET_SHUTTER_SPEED = 0x902C
    const val FUJI_SET_APERTURE = 0x902D
    const val FUJI_SET_EXPOSURE_COMPENSATION = 0x902E
    const val FUJI_CANCEL_INITIATE_CAPTURE = 0x9030
    const val FUJI_PROP_PRIORITY_MODE = 0xD207
    const val FUJI_PROP_AF_CONTROL = 0xD208
    const val FUJI_PROP_AF_STATUS = 0xD209
    const val FUJI_PROP_CURRENT_STATE = 0xD212
    const val FUJI_PROP_LIVE_VIEW_IMAGE_SIZE = 0xD174
    const val FUJI_PROP_LIVE_VIEW_IMAGE_QUALITY = 0xD173
    const val FUJI_PROP_LIVE_VIEW_CONDITION = 0xD175
    const val FUJI_PREVIEW_OBJECT_HANDLE = 0x80000001L

    const val PANASONIC_GET_PROPERTY = 0x9402
    const val PANASONIC_SET_PROPERTY = 0x9403
    const val PANASONIC_INITIATE_CAPTURE = 0x9404
    const val PANASONIC_GET_CAPTURE_TARGET = 0x940A
    const val PANASONIC_SET_CAPTURE_TARGET = 0x940B
    const val PANASONIC_MOVIE_REC_CONTROL = 0x940C
    const val PANASONIC_POWER_CONTROL = 0x940D
    const val PANASONIC_PLAY_CONTROL = 0x940E
    const val PANASONIC_LIVEVIEW = 0x9412
    const val PANASONIC_GET_LIVEVIEW_PARAMETERS = 0x9414
    const val PANASONIC_SET_LIVEVIEW_PARAMETERS = 0x9415
    const val PANASONIC_MANUAL_FOCUS_DRIVE = 0x9416
    const val PANASONIC_CHANGE_EVENT = 0x9603
    const val PANASONIC_GET_FROM_EVENT_INFO = 0x9605
    const val PANASONIC_CTRL_LIVEVIEW = 0x9705
    const val PANASONIC_LIVEVIEW_IMAGE = 0x9706
    const val PANASONIC_PROP_SHUTTER_SPEED = 0x02000030L
    const val PANASONIC_PROP_ISO = 0x02000020L
    const val PANASONIC_PROP_APERTURE = 0x02000040L
    const val PANASONIC_PROP_EXPOSURE = 0x02000060L
    const val PANASONIC_PROP_WHITE_BALANCE = 0x02000050L
    const val PANASONIC_PROP_CAMERA_MODE = 0x02000080L
    const val PANASONIC_PROP_REC_CTRL_RELEASE = 0x03000010L
    const val PANASONIC_PROP_REC_CTRL_AFAE = 0x03000020L
    const val PANASONIC_LIVEVIEW_START = 0x0D000010L
    const val PANASONIC_LIVEVIEW_STOP = 0x0D000011L
    const val PANASONIC_CAPTURE_TRIGGER = 0x03000011L

    const val SONY_SDIO_CONNECT = 0x9201
    const val SONY_GET_EXT_DEVICE_INFO = 0x9202
    const val SONY_SET_DEVICE_CONTROL_A = 0x9205
    const val SONY_SET_DEVICE_CONTROL_B = 0x9207
    const val SONY_GET_ALL_DEVICE_PROP_DATA = 0x9209
    const val SONY_GET_ROOT_DIR_HANDLES = 0x923B
    const val SONY_GET_PARTIAL_OBJECT = 0x923D

    const val SONY_PROP_OBJECT_IN_MEMORY = 0xD215
    const val SONY_PROP_STILL_IMAGE = 0xD2C2
    const val SONY_PROP_STORE_DESTINATION = 0xD222
    const val SONY_PROP_PREVIEW_IMAGE_SIZE = 0xD26A

    const val DT_INT8 = 1
    const val DT_UINT8 = 2
    const val DT_INT16 = 3
    const val DT_UINT16 = 4
    const val DT_INT32 = 5
    const val DT_UINT32 = 6
    const val DT_INT64 = 7
    const val DT_UINT64 = 8

    const val SONY_EXT_DEVICE_INFO_VERSION = 0xC8
    const val SONY_EXT_DEVICE_INFO_AF_VERSION = 0x012C
    const val SONY_BUSY_MAX_RETRIES = 100
    const val SONY_BUSY_RETRY_DELAY_MS = 20
    const val SONY_CAPTURE_DOWN_VALUE = 2
    const val SONY_CAPTURE_RELEASE_VALUE = 1
    const val SONY_CAPTURE_HOLD_MS = 1000

    const val SONY_BUF_HANDLE_BEGIN = 0xFFFFC001L
    const val SONY_BUF_HANDLE_COUNT = 16
    const val SONY_BUF_VIEWFINDER_MAGIC = 0xFFFFC002L

    const val RC_OK = 0x2001
    const val RC_GENERAL_ERROR = 0x2002
    const val RC_SESSION_NOT_OPEN = 0x2003
    const val RC_OPERATION_NOT_SUPPORTED = 0x2005
    const val RC_INCOMPLETE_TRANSFER = 0x2007
    const val RC_INVALID_OBJECT_HANDLE = 0x2009
    const val RC_STORE_NOT_AVAILABLE = 0x2013
    const val RC_DEVICE_BUSY = 0x2019
    const val RC_ACCESS_DENIED = 0x200F
    const val RC_INVALID_PARAMETER = 0x201D
    const val RC_SESSION_ALREADY_OPEN = 0x201E
    const val RC_NIKON_CHANGE_CAMERA_MODE_FAILED = 0xA003
    const val RC_NIKON_INVALID_STATUS = 0xA004
    const val RC_NIKON_NOT_LIVE_VIEW = 0xA00B
    const val RC_SONY_BUSY_ALT = 0xA200
    const val RC_NIKON_BULB_RELEASE_BUSY = 0xA200
    const val RC_NIKON_SILENT_RELEASE_BUSY = 0xA201
    const val RC_NIKON_BUSY_ALT = 0xA207
    const val RC_CANON_OBJECT_NOT_READY = 0xA102

    const val EV_OBJECT_ADDED = 0x4002
    const val EV_OBJECT_REMOVED = 0x4004
    const val EVENT_CANON_PROPERTY_CHANGED = 0xC189
    const val EVENT_CANON_OBJECT_ADDED_EX = 0xC181
    const val EVENT_CANON_OBJECT_ADDED_EX64 = 0xC1A7
    const val EVENT_CANON_OBJECT_ADDED_EX64_LFN = 0xC1B6
    const val EVENT_FUJI_PREVIEW_AVAILABLE = 0xC001
    const val EVENT_FUJI_OBJECT_ADDED = 0xC004
    const val EVENT_PANASONIC_OBJECT_ADDED = 0xC108
    const val EVENT_PANASONIC_OBJECT_ADDED_SDRAM = 0xC109

    const val OF_UNDEFINED = 0x3000
    const val OF_ASSOCIATION = 0x3001
    const val OF_JPEG = 0x3801
    const val OF_TIFF = 0x380D
    const val OF_NEF = 0x380E
    const val OF_DNG = 0x380B
    const val OF_ARW = 0xB101
    const val OF_RAW_GENERIC = 0x3810

    const val NK_PROP_LIVE_VIEW_IMAGE_SIZE = 0xD1AC
    const val NK_PROP_LIVE_VIEW_IMAGE_SIZE_ALT = 0xD1BC

    const val SONY_ROOT_DIR_PROBE_TIMEOUT_MS = 1500

    fun responseName(code: Int): String = when (code) {
        RC_OK -> "OK"
        RC_GENERAL_ERROR -> "GeneralError"
        RC_SESSION_NOT_OPEN -> "SessionNotOpen"
        RC_OPERATION_NOT_SUPPORTED -> "OperationNotSupported"
        RC_INCOMPLETE_TRANSFER -> "IncompleteTransfer"
        RC_INVALID_OBJECT_HANDLE -> "InvalidObjectHandle"
        RC_STORE_NOT_AVAILABLE -> "StoreNotAvailable"
        RC_DEVICE_BUSY -> "DeviceBusy"
        RC_ACCESS_DENIED -> "AccessDenied"
        RC_INVALID_PARAMETER -> "InvalidParameter"
        RC_SESSION_ALREADY_OPEN -> "SessionAlreadyOpen"
        RC_NIKON_CHANGE_CAMERA_MODE_FAILED -> "NikonChangeCameraModeFailed"
        RC_NIKON_INVALID_STATUS -> "NikonInvalidStatus"
        RC_NIKON_NOT_LIVE_VIEW -> "NikonNotLiveView"
        RC_SONY_BUSY_ALT -> "BusyAlt(0xA200)"
        RC_NIKON_SILENT_RELEASE_BUSY -> "NikonSilentReleaseBusy"
        RC_NIKON_BUSY_ALT -> "NikonBusyAlt(0xA207)"
        RC_CANON_OBJECT_NOT_READY -> "CanonObjectNotReady"
        else -> String.format("0x%04X", code)
    }

    fun operationName(op: Int): String = when (op) {
        OP_GET_DEVICE_INFO -> "GetDeviceInfo"
        OP_OPEN_SESSION -> "OpenSession"
        OP_CLOSE_SESSION -> "CloseSession"
        OP_GET_STORAGE_IDS -> "GetStorageIDs"
        OP_GET_STORAGE_INFO -> "GetStorageInfo"
        OP_GET_OBJECT_HANDLES -> "GetObjectHandles"
        OP_GET_OBJECT_INFO -> "GetObjectInfo"
        OP_GET_OBJECT -> "GetObject"
        OP_GET_THUMB -> "GetThumb"
        OP_DELETE_OBJECT -> "DeleteObject"
        OP_INITIATE_CAPTURE -> "InitiateCapture"
        OP_TERMINATE_OPEN_CAPTURE -> "TerminateOpenCapture"
        OP_GET_PARTIAL_OBJECT -> "GetPartialObject"
        OP_INITIATE_OPEN_CAPTURE -> "InitiateOpenCapture"
        MTP_GET_OBJECT_PROPS_SUPPORTED -> "MTP_GetObjectPropsSupported"
        MTP_GET_OBJECT_PROP_DESC -> "MTP_GetObjectPropDesc"
        MTP_GET_OBJECT_PROP_VALUE -> "MTP_GetObjectPropValue"
        MTP_GET_OBJ_PROP_LIST -> "MTP_GetObjPropList"
        SONY_SDIO_CONNECT -> "SonySDIOConnect"
        SONY_GET_EXT_DEVICE_INFO -> "SonyGetExtDeviceInfo"
        SONY_SET_DEVICE_CONTROL_A -> "SonySetDeviceControlA"
        SONY_SET_DEVICE_CONTROL_B -> "SonySetDeviceControlB"
        SONY_GET_ALL_DEVICE_PROP_DATA -> "SonyGetAllDevicePropData"
        SONY_GET_ROOT_DIR_HANDLES -> "SonyGetRootDirHandles"
        SONY_GET_PARTIAL_OBJECT -> "SonyGetPartialObject"
        NK_CHANGE_CAMERA_MODE -> "NikonChangeCameraMode"
        NK_GET_EVENT -> "NikonGetEvent"
        NK_DEVICE_READY -> "NikonDeviceReady"
        NK_GET_LIVE_VIEW_IMAGE -> "NikonGetLiveViewImage"
        NK_START_LIVE_VIEW -> "NikonStartLiveView"
        NK_END_LIVE_VIEW -> "NikonEndLiveView"
        CANON_GET_STORAGE_IDS -> "CanonGetStorageIDs"
        CANON_GET_STORAGE_INFO -> "CanonGetStorageInfo"
        CANON_GET_OBJECT_INFO -> "CanonGetObjectInfo"
        CANON_GET_OBJECT -> "CanonGetObject"
        CANON_GET_PARTIAL_OBJECT -> "CanonGetPartialObject"
        CANON_GET_OBJECT_INFO_EX -> "CanonGetObjectInfoEx"
        CANON_REMOTE_RELEASE -> "CanonRemoteRelease"
        CANON_SET_DEVICE_PROP_VALUE_EX -> "CanonSetDevicePropValueEx"
        CANON_SET_REMOTE_MODE -> "CanonSetRemoteMode"
        CANON_SET_EVENT_MODE -> "CanonSetEventMode"
        CANON_GET_EVENT -> "CanonGetEvent"
        CANON_TRANSFER_COMPLETE -> "CanonTransferComplete"
        CANON_PC_HDD_CAPACITY -> "CanonPcHddCapacity"
        CANON_KEEP_DEVICE_ON -> "CanonKeepDeviceOn"
        CANON_REQUEST_DEVICE_PROP_VALUE -> "CanonRequestDevicePropValue"
        CANON_REMOTE_RELEASE_ON -> "CanonRemoteReleaseOn"
        CANON_REMOTE_RELEASE_OFF -> "CanonRemoteReleaseOff"
        CANON_SET_REQUEST_OLC_INFO_GROUP -> "CanonSetRequestOLCInfoGroup"
        CANON_INITIATE_VIEWFINDER -> "CanonInitiateViewfinder"
        CANON_TERMINATE_VIEWFINDER -> "CanonTerminateViewfinder"
        CANON_GET_VIEWFINDER_DATA -> "CanonGetViewFinderData"
        CANON_DO_AF -> "CanonDoAf"
        CANON_AF_CANCEL -> "CanonAfCancel"
        FUJI_GET_CAPTURE_PREVIEW -> "FujiGetCapturePreview"
        FUJI_SET_FOCUS_POINT -> "FujiSetFocusPoint"
        FUJI_RESET_FOCUS_POINT -> "FujiResetFocusPoint"
        FUJI_GET_DEVICE_INFO -> "FujiGetDeviceInfo"
        FUJI_SET_SHUTTER_SPEED -> "FujiSetShutterSpeed"
        FUJI_SET_APERTURE -> "FujiSetAperture"
        FUJI_SET_EXPOSURE_COMPENSATION -> "FujiSetExposureCompensation"
        FUJI_CANCEL_INITIATE_CAPTURE -> "FujiCancelInitiateCapture"
        PANASONIC_GET_PROPERTY -> "PanasonicGetProperty"
        PANASONIC_SET_PROPERTY -> "PanasonicSetProperty"
        PANASONIC_INITIATE_CAPTURE -> "PanasonicInitiateCapture"
        PANASONIC_LIVEVIEW -> "PanasonicLiveview"
        PANASONIC_GET_LIVEVIEW_PARAMETERS -> "PanasonicGetLiveviewParameters"
        PANASONIC_SET_LIVEVIEW_PARAMETERS -> "PanasonicSetLiveviewParameters"
        PANASONIC_LIVEVIEW_IMAGE -> "PanasonicLiveviewImage"
        PANASONIC_CHANGE_EVENT -> "PanasonicChangeEvent"
        PANASONIC_GET_FROM_EVENT_INFO -> "PanasonicGetFromEventInfo"
        else -> String.format("0x%04X", op)
    }
}
