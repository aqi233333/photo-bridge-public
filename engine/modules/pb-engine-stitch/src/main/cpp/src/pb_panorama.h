#pragma once
#include "pb_frame_source.h"
namespace pbstitch::detail {
StitchResult panorama(const FrameSource&,const StitchConfig&,const std::string&,const ProgressFn&,const CancelFn&);
}
