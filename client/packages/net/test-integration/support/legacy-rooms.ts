import { fromBinary } from "@bufbuild/protobuf";
import {
  type RoomSnapshotResponse,
  type RoundState,
  RoundStateSchema,
  type SpinResponse,
  SpinResponseSchema,
} from "@bzn/protocol";
import { InstantClient, RoundClient } from "../../src/game-client.js";

/** @deprecated Giữ kiểu dữ liệu của SDK thử nghiệm. Module mới dùng RoundRoom. */
export class BauCuaRoom extends RoundClient<RoundState> {
  protected decode(snapshot: RoomSnapshotResponse) {
    return fromBinary(RoundStateSchema, snapshot.state);
  }
}

/** @deprecated Giữ kiểu dữ liệu của SDK thử nghiệm. Module mới dùng InstantRoom. */
export class MiniPokerRoom extends InstantClient<SpinResponse> {
  protected decode(body: Uint8Array) {
    return fromBinary(SpinResponseSchema, body);
  }
}
