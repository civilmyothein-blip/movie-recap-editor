// frontend/assets/js/api.js
// On-device API module. NO backend server, NO API URL.
// Video is copied into app storage in chunks and subtitles are burned
// on the phone with FFmpegKit (native plugin "FfmpegRender").

function nativePlugin() {
    if (window.Capacitor && window.Capacitor.Plugins && window.Capacitor.Plugins.FfmpegRender) {
        return window.Capacitor.Plugins.FfmpegRender;
    }
    return null;
}

function requireNative() {
    const plugin = nativePlugin();
    if (!plugin) {
        throw new Error('On-device render works only inside the Android app (not in a web browser).');
    }
    return plugin;
}

function arrayBufferToBase64(buffer) {
    const bytes = new Uint8Array(buffer);
    let binary = '';
    const step = 0x8000;
    for (let i = 0; i < bytes.length; i += step) {
        binary += String.fromCharCode.apply(null, bytes.subarray(i, i + step));
    }
    return btoa(binary);
}

const ASS_COLORS = {
    white: 'FFFFFF', yellow: '00FFFF', cyan: 'FFFF00',
    lime: '00FF00', red: '0000FF', black: '000000'
};

function assColor(name, opacity) {
    const bgr = ASS_COLORS[(name || 'white').toLowerCase()] || 'FFFFFF';
    const alpha = Math.round(255 * (1 - (opacity == null ? 1 : opacity)));
    return '&H' + alpha.toString(16).padStart(2, '0').toUpperCase() + bgr;
}

function srtTimeToAss(t) {
    const m = t.trim().match(/(\d+):(\d{2}):(\d{2})[,.](\d{1,3})/);
    if (!m) return '0:00:00.00';
    const centis = Math.floor(parseInt(m[4].padEnd(3, '0'), 10) / 10);
    return parseInt(m[1], 10) + ':' + m[2] + ':' + m[3] + '.' + String(centis).padStart(2, '0');
}

function parseSrtBlocks(srtContent) {
    const blocks = [];
    const parts = String(srtContent || '').replace(/\r\n/g, '\n').trim().split(/\n\s*\n/);
    for (const part of parts) {
        const lines = part.split('\n').filter(l => l.trim() !== '');
        if (lines.length < 2) continue;
        const timeIdx = lines.findIndex(l => l.includes('-->'));
        if (timeIdx < 0) continue;
        const tm = lines[timeIdx].match(/([\d:,.]+)\s*-->\s*([\d:,.]+)/);
        if (!tm) continue;
        const text = lines.slice(timeIdx + 1).join('\n').trim();
        if (!text) continue;
        blocks.push({ start: tm[1], end: tm[2], text: text });
    }
    return blocks;
}

function srtToAss(srtContent, style) {
    style = style || {};
    const font = (style.font || 'sans-serif').replace(/,/g, ' ');
    const size = parseInt(style.size, 10) || 24;
    const primary = assColor(style.color || 'white', 1);
    const position = style.position || 'bottom';
    const alignment = position === 'top' ? 8 : (position === 'middle' ? 5 : 2);
    const marginV = position === 'middle' ? 10 : 30;
    let borderStyle = 1;
    let backColour = assColor('black', 0.6);
    if (style.background && style.background !== 'none') {
        const parts = String(style.background).split('@');
        borderStyle = 3;
        backColour = assColor(parts[0] || 'black', parts[1] ? parseFloat(parts[1]) : 0.75);
    }
    const header = [
        '[Script Info]',
        'Title: Movie Recap Subtitles',
        'ScriptType: v4.00+',
        'WrapStyle: 0',
        'ScaledBorderAndShadow: yes',
        'PlayResX: 1280',
        'PlayResY: 720',
        '',
        '[V4+ Styles]',
        'Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding',
        'Style: Default,' + font + ',' + (size * 2) + ',' + primary + ',' + primary + ',' + assColor('black', 1) + ',' + backColour + ',0,0,0,0,100,100,0,0,' + borderStyle + ',2,1,' + alignment + ',40,40,' + marginV + ',1',
        '',
        '[Events]',
        'Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text'
    ].join('\n');
    const events = parseSrtBlocks(srtContent).map(function (b) {
        const text = b.text.replace(/\{/g, '\\{').replace(/\}/g, '\\}').replace(/\n/g, '\\N');
        return 'Dialogue: 0,' + srtTimeToAss(b.start) + ',' + srtTimeToAss(b.end) + ',Default,,0,0,0,,' + text;
    });
    return header + '\n' + events.join('\n') + '\n';
}

class API {
    static async uploadVideo(file) {
        const plugin = requireNative();
        const begin = await plugin.beginUpload({ name: file.name });
        const uploadId = begin.upload_id;
        const CHUNK = 1024 * 1024;
        for (let offset = 0; offset < file.size; offset += CHUNK) {
            const slice = file.slice(offset, Math.min(offset + CHUNK, file.size));
            const buffer = await slice.arrayBuffer();
            await plugin.appendChunk({ upload_id: uploadId, data: arrayBufferToBase64(buffer) });
        }
        const result = await plugin.finishUpload({ upload_id: uploadId, name: file.name });
        if (window.Capacitor && window.Capacitor.convertFileSrc && result.path) {
            result.preview_url = window.Capacitor.convertFileSrc('file://' + result.path);
        }
        return result;
    }

    static async uploadSrt(file) {
        const text = await file.text();
        if (!text.trim()) throw new Error('SRT file is empty');
        return { success: true, filename: file.name, content_length: text.length, preview: text.slice(0, 500) };
    }

    static async processSubtitle(srtContent, style) {
        const blocks = parseSrtBlocks(srtContent);
        if (blocks.length === 0) throw new Error('Invalid SRT format: no subtitle blocks found');
        return { success: true, subtitle_count: blocks.length, is_valid: true };
    }

    static async renderVideo(videoPath, srtContent, style, quality) {
        const plugin = requireNative();
        if (!videoPath) throw new Error('Video not found on device. Please select the video again in the editor.');
        return plugin.render({ video_path: videoPath, ass_content: srtToAss(srtContent, style), quality: quality || 'medium' });
    }

    static async getRenderStatus(jobId) {
        return requireNative().getStatus({ job_id: jobId });
    }

    static async saveRendered(jobId) {
        return requireNative().saveToGallery({ job_id: jobId });
    }

    static async shareRendered(jobId) {
        return requireNative().shareVideo({ job_id: jobId });
    }

    static downloadVideo(jobId) {
        return null;
    }
}

const SessionData = {
    getVideoFile: () => Storage.get('video_file'),
    setVideoFile: (data) => Storage.set('video_file', data),
    getSrtFile: () => Storage.get('srt_file'),
    setSrtFile: (data) => Storage.set('srt_file', data),
    getSrtContent: () => Storage.get('srt_content'),
    setSrtContent: (content) => Storage.set('srt_content', content),
    getSubtitleStyle: () => Storage.get('subtitle_style', {
        font: 'Inter', size: '24', color: 'white', background: 'black@0.75', position: 'bottom'
    }),
    setSubtitleStyle: (style) => Storage.set('subtitle_style', style),
    getRenderJob: () => Storage.get('render_job'),
    setRenderJob: (job) => Storage.set('render_job', job),
    clear: () => {
        Storage.remove('video_file');
        Storage.remove('srt_file');
        Storage.remove('srt_content');
        Storage.remove('subtitle_style');
        Storage.remove('render_job');
    }
};
