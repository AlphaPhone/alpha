class ElizaVoiceSessionUplink extends AudioWorkletProcessor {
  constructor() {
    super();
    this.targetFrames = Math.max(128, Math.round(sampleRate * 0.032));
    this.batch = new Float32Array(this.targetFrames);
    this.offset = 0;
  }

  process(inputs) {
    const input = inputs[0];
    if (!input || input.length === 0) return true;
    const frames = input[0] ? input[0].length : 0;
    if (frames === 0) return true;
    const channels = input.length;
    for (let i = 0; i < frames; i += 1) {
      let sum = 0;
      for (let channelIndex = 0; channelIndex < channels; channelIndex += 1) {
        const channel = input[channelIndex];
        sum += channel ? channel[i] || 0 : 0;
      }
      this.batch[this.offset] = sum / channels;
      this.offset += 1;
      if (this.offset >= this.targetFrames) {
        const out = this.batch;
        this.batch = new Float32Array(this.targetFrames);
        this.offset = 0;
        this.port.postMessage({ pcm: out, sampleRate }, [out.buffer]);
      }
    }
    return true;
  }
}

registerProcessor("eliza-voice-session-uplink", ElizaVoiceSessionUplink);
