/* SPDX-License-Identifier: GPL-3.0-or-later */
'use strict';
const code = {ru: 'ru', zh: 'zh-Hans'};
const instance = WebAssembly.instantiateStreaming(fetch('/tinyasr.wasm'), {
    env: {now: () => performance.now() / 1000}
});
const textDecoder = new TextDecoder();
const textEncoder = new TextEncoder();
let engine, loadedModel = 0, loadedLanguage;

function allocate(bytes) {
    const address = engine.tinyasr_alloc(bytes.length);
    if (!address) throw new Error('allocation failed');
    new Uint8Array(engine.memory.buffer).set(bytes, address);
    return [address, bytes.length];
}
function release([address, length]) {
    engine.tinyasr_dealloc(address, length);
}
function string(address) {
    if (!address) return '';
    const bytes = new Uint8Array(engine.memory.buffer);
    return textDecoder.decode(bytes.subarray(address, bytes.indexOf(0, address)));
}
async function get(path) {
    const response = await fetch(path, {cache: 'no-store'});
    if (!response.ok) throw new Error('local resource unavailable');
    return new Uint8Array(await response.arrayBuffer());
}
async function load(language) {
    engine ||= (await instance).instance.exports;
    if (loadedLanguage === language) return;
    if (loadedModel) engine.tinyasr_free(loadedModel);
    loadedModel = 0;
    loadedLanguage = undefined;
    const [model, vad] = await Promise.all([get('/model/' + language), get('/vad')]);
    const modelBuffer = allocate(model);
    try {
        const vadBuffer = allocate(vad);
        try {
            loadedModel = engine.tinyasr_load(...modelBuffer, ...vadBuffer, 0, 0);
        } finally { release(vadBuffer); }
    } finally { release(modelBuffer); }
    if (!loadedModel) throw new Error('invalid model');
    loadedLanguage = language;
}
async function decode(id, language) {
    await load(language);
    const audio = allocate(await get('/audio/' + id));
    const tag = allocate(textEncoder.encode(code[language] + '\0'));
    let file = 0, text = '';
    try {
        file = engine.tinyasr_file_new(loadedModel, audio[0], audio[1] / 4, tag[0], 4);
        if (!file) throw new Error('decoder initialization failed');
        for (let piece; (piece = engine.tinyasr_file_next(file));) {
            for (const word of JSON.parse(string(piece))) {
                if (text && !word.join) text += ' ';
                text += word.text;
            }
        }
        return text.trim().slice(0, 3000);
    } finally {
        if (file) engine.tinyasr_file_free(file);
        release(tag); release(audio);
    }
}
self.onmessage = async ({data: {id, language}}) => {
    try {
        if (!Object.hasOwn(code, language)) throw new Error('unsupported language');
        postMessage({id, text: await decode(id, language)});
    } catch {
        postMessage({id, text: null});
    }
};
