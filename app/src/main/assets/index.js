/* SPDX-License-Identifier: GPL-3.0-or-later */
'use strict';
const decoder = new Worker('/decoder.js');
decoder.onmessage = ({data}) => NativeSpeech.result(data.id, data.text);
decoder.onerror = () => NativeSpeech.failure();
window.recognize = (id, language) => decoder.postMessage({id, language});
NativeSpeech.ready();
