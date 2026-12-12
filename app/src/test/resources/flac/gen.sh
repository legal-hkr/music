#!/bin/sh
# FLAC test vectors for FlacDecoderTest: synthetic signals encoded by ffmpeg's FLAC encoder with different settings, and
# the SHA-256 of ffmpeg's own decode of each file (PCM little-endian: 16, packed 24 or 32 bit, interleaved; for seven
# channels ffmpeg's 6.1 order FL FR FC LFE BC SL SR is moved to Music's FL FR FC LFE BL BR BC).
# Usage: gen.sh <output dir>   (FFMPEG = the ffmpeg to use, ffmpeg by default; writes <name>.flac and vectors.txt)
set -eu
out=$1
ff=${FFMPEG:-ffmpeg}
mkdir -p "$out"
: > "$out/vectors.txt"

# name, bits, rate, seconds, channels, layout, lavfi source, encoder options, filter on ffmpeg's decode (optional)
make() {
    name=$1 bits=$2 rate=$3 secs=$4 channels=$5 layout=$6 src=$7 opts=$8 decoded=${9:-anull}
    case $bits in
        16) fmt=s16 pcm=s16le bytes=2 ;;
        24) fmt=s32 pcm=s24le bytes=3 ;;
        *) fmt=s32 pcm=s32le bytes=4 ;;
    esac
    # shellcheck disable=SC2086
    "$ff" -hide_banner -loglevel error -y -f lavfi -i "$src" \
        -af "aformat=sample_fmts=$fmt:sample_rates=$rate:channel_layouts=$layout,atrim=end=$secs" \
        -c:a flac -bits_per_raw_sample "$bits" $opts -map_metadata -1 -fflags +bitexact -flags:a +bitexact "$out/$name.flac"
    "$ff" -hide_banner -loglevel error -i "$out/$name.flac" -af "$decoded" -f "$pcm" -c:a "pcm_$pcm" - > "$out/$name.pcm"
    size=$(wc -c < "$out/$name.pcm")
    sum=$(sha256sum < "$out/$name.pcm" | cut -d' ' -f1)
    rm "$out/$name.pcm"
    echo "$name $bits $rate $channels $((size / channels / bytes)) $sum" >> "$out/vectors.txt"
}

tone() { echo "$1*sin(2*PI*$2*t)"; }
two="$(tone 0.4 440)+$(tone 0.2 3001)+0.05*sin(2*PI*17*t*t*t)|$(tone 0.3 660)+$(tone 0.25 5003)"
noise="random(0)*1.9-0.95|random(1)*1.9-0.95"

# Stereo at the default setting, then every stereo coding forced
make s16_stereo_44k 16 44100 0.5 2 stereo "aevalsrc=$two:s=44100" ""
make s16_independent 16 44100 0.3 2 stereo "aevalsrc=$two:s=44100" "-ch_mode indep"
make s16_left_side 16 44100 0.3 2 stereo "aevalsrc=$two:s=44100" "-ch_mode left_side"
make s16_right_side 16 44100 0.3 2 stereo "aevalsrc=$two:s=44100" "-ch_mode right_side"
make s16_mid_side 16 44100 0.3 2 stereo "aevalsrc=$two:s=44100" "-ch_mode mid_side"
# Prediction: LPC up to order 32 with partition orders up to 8, fixed predictors, and LPC of low orders
make s16_lpc32 16 44100 0.4 2 stereo "aevalsrc=$two:s=44100" "-compression_level 12 -min_partition_order 0 -max_partition_order 8"
make s16_fixed 16 44100 0.3 2 stereo "aevalsrc=$two:s=44100" "-lpc_type fixed"
make s16_lpc_low 16 44100 0.3 2 stereo "aevalsrc=$two:s=44100" "-min_prediction_order 1 -max_prediction_order 2 -lpc_coeff_precision 4"
# Constant (silence), verbatim (full-scale noise), wasted bits (low 8 bits always zero), and a short last frame
make s16_silence 16 44100 0.2 2 stereo "aevalsrc=0|0:s=44100" ""
make s16_noise 16 44100 0.2 2 stereo "aevalsrc=$noise:s=44100" ""
make s16_wasted 16 44100 0.3 2 stereo "aevalsrc=floor(128*($(tone 0.6 440)))/128|floor(128*($(tone 0.5 220)))/128:s=44100" ""
make s16_mono_22k 16 22050 0.37 1 mono "aevalsrc=$(tone 0.5 1000)+$(tone 0.1 7001):s=22050" ""
# Block sizes: every kind of block size code (table entries, 8-bit and 16-bit explicit)
for size in 192 576 1152 256 512 2048 4096 8192 16384 100 1000 4097; do
    make s16_block_$size 16 44100 0.4 2 stereo "aevalsrc=$two:s=44100" "-frame_size $size"
done
make s16_block_32768 16 44100 0.8 2 stereo "aevalsrc=$two:s=44100" "-frame_size 32768"
# Sample rate codes: from the table, in kHz, in Hz and in tens of Hz
for rate in 8000 16000 24000 32000 48000 88200 176400 192000 12000 11025 100010; do
    make s16_rate_$rate 16 $rate 0.1 2 stereo "aevalsrc=$two:s=$rate" ""
done
# 24 bits: tones at 96 kHz, deep LPC, noise (Rice parameters past 14), wasted bits
make s24_stereo_96k 24 96000 0.3 2 stereo "aevalsrc=$two:s=96000" ""
make s24_lpc32 24 96000 0.3 2 stereo "aevalsrc=$two:s=96000" "-compression_level 12 -max_partition_order 8"
make s24_noise 24 48000 0.2 2 stereo "aevalsrc=$noise:s=48000" ""
make s24_side_noise 24 48000 0.2 2 stereo "aevalsrc=random(0)*1.9-0.95|0.95-random(0)*1.9:s=48000" "-ch_mode left_side"
make s24_wasted 24 48000 0.2 2 stereo "aevalsrc=floor(1024*($(tone 0.6 440)))/1024|floor(1024*($(tone 0.5 220)))/1024:s=48000" ""
# Multichannel: every layout FLAC defines
make s16_3_0 16 48000 0.2 3 3.0 "aevalsrc=$(tone 0.3 300)|$(tone 0.3 400)|$(tone 0.3 500):s=48000" ""
make s16_quad 16 48000 0.2 4 quad "aevalsrc=$(tone 0.3 300)|$(tone 0.3 400)|$(tone 0.3 500)|$(tone 0.3 600):s=48000" ""
make s16_5_0 16 48000 0.2 5 5.0 "aevalsrc=$(tone 0.3 300)|$(tone 0.3 400)|$(tone 0.3 500)|$(tone 0.3 600)|$(tone 0.3 700):s=48000" ""
make s24_5_1 24 48000 0.2 6 5.1 "aevalsrc=$(tone 0.3 300)|$(tone 0.3 400)|$(tone 0.3 500)|$(tone 0.3 60)|$(tone 0.3 700)|$(tone 0.3 800):s=48000" ""
make s16_6_1 16 48000 0.2 7 6.1 "aevalsrc=$(tone 0.3 300)|$(tone 0.3 400)|$(tone 0.3 500)|$(tone 0.3 60)|$(tone 0.3 700)|$(tone 0.3 800)|$(tone 0.3 900):s=48000" "" \
    "pan=7c|c0=c0|c1=c1|c2=c2|c3=c3|c4=c5|c5=c6|c6=c4"
make s16_7_1 16 48000 0.2 8 7.1 "aevalsrc=$(tone 0.3 300)|$(tone 0.3 400)|$(tone 0.3 500)|$(tone 0.3 60)|$(tone 0.3 700)|$(tone 0.3 800)|$(tone 0.3 900)|$(tone 0.3 1000):s=48000" ""
# 32 bits (ffmpeg calls its encoder experimental there): tones and full-scale noise, side channels 33 bits wide
make s32_stereo 32 48000 0.2 2 stereo "aevalsrc=$two:s=48000" "-strict experimental"
make s32_side_noise 32 48000 0.2 2 stereo "aevalsrc=random(0)*1.9-0.95|0.95-random(0)*1.9:s=48000" "-strict experimental -ch_mode left_side"
