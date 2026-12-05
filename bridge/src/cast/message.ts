/**
 * The Cast v2 wire format: each message is a 4-byte big-endian length followed by
 * a CastMessage protobuf. Only that one message type exists, so it's encoded by
 * hand here rather than pulling in a protobuf library.
 *
 *   message CastMessage {
 *     required ProtocolVersion protocol_version = 1;  // always 0 (CASTV2_1_0)
 *     required string source_id = 2;
 *     required string destination_id = 3;
 *     required string namespace = 4;
 *     required PayloadType payload_type = 5;          // 0 = STRING, 1 = BINARY
 *     optional string payload_utf8 = 6;
 *     optional bytes payload_binary = 7;
 *   }
 */

export interface CastMessage {
  sourceId: string;
  destinationId: string;
  namespace: string;
  /** The JSON payload, as text. Binary payloads (only used for device auth) are not supported. */
  data: string;
}

/** Messages bigger than this are refused; real ones are a few kilobytes. */
export const MAX_MESSAGE_BYTES = 64 * 1024;

function varint(n: number): number[] {
  const out: number[] = [];
  while (n > 0x7f) {
    out.push((n & 0x7f) | 0x80);
    n >>>= 7;
  }
  out.push(n);
  return out;
}

function field(tag: number, wireType: number): number[] {
  return varint((tag << 3) | wireType);
}

function stringField(tag: number, value: string): number[] {
  const bytes = Buffer.from(value, 'utf8');
  return [...field(tag, 2), ...varint(bytes.length), ...bytes];
}

export function encode(m: CastMessage): Buffer {
  const body = Buffer.from([
    ...field(1, 0),
    0,
    ...stringField(2, m.sourceId),
    ...stringField(3, m.destinationId),
    ...stringField(4, m.namespace),
    ...field(5, 0),
    0,
    ...stringField(6, m.data),
  ]);
  const frame = Buffer.alloc(4 + body.length);
  frame.writeUInt32BE(body.length, 0);
  body.copy(frame, 4);
  return frame;
}

export function decode(body: Buffer): CastMessage {
  const m: CastMessage = { sourceId: '', destinationId: '', namespace: '', data: '' };
  let i = 0;
  const readVarint = () => {
    let result = 0;
    let shift = 0;
    for (;;) {
      if (i >= body.length) throw new Error('Truncated Cast message');
      const b = body[i++]!;
      result += (b & 0x7f) * 2 ** shift;
      if (!(b & 0x80)) return result;
      shift += 7;
      if (shift > 35) throw new Error('Bad varint in Cast message');
    }
  };
  while (i < body.length) {
    const key = readVarint();
    const tag = key >>> 3;
    const wire = key & 7;
    if (wire === 0) {
      readVarint();
    } else if (wire === 2) {
      const len = readVarint();
      if (i + len > body.length) throw new Error('Truncated Cast message');
      const value = body.subarray(i, i + len);
      i += len;
      if (tag === 2) m.sourceId = value.toString('utf8');
      else if (tag === 3) m.destinationId = value.toString('utf8');
      else if (tag === 4) m.namespace = value.toString('utf8');
      else if (tag === 6) m.data = value.toString('utf8');
    } else {
      throw new Error(`Unsupported wire type ${wire} in Cast message`);
    }
  }
  return m;
}

/** Splits a byte stream into messages. */
export class FrameReader {
  private buffer: Buffer = Buffer.alloc(0);

  /** Feeds bytes in; returns every complete message now available. */
  push(chunk: Buffer): CastMessage[] {
    this.buffer = this.buffer.length ? Buffer.concat([this.buffer, chunk]) : chunk;
    const out: CastMessage[] = [];
    while (this.buffer.length >= 4) {
      const len = this.buffer.readUInt32BE(0);
      if (len > MAX_MESSAGE_BYTES) throw new Error(`Cast message too large (${len} bytes)`);
      if (this.buffer.length < 4 + len) break;
      out.push(decode(this.buffer.subarray(4, 4 + len)));
      this.buffer = this.buffer.subarray(4 + len);
    }
    return out;
  }
}
