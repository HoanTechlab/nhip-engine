import { readFileSync } from "node:fs";
import { create, type DescEnum, fromBinary, getOption, hasOption, toBinary } from "@bufbuild/protobuf";
import { describe, expect, it } from "vitest";
import {
  BalanceEventSchema,
  BalanceSchema,
  Currency,
  EnvelopeSchema,
  file_bzn_client_v1alpha1_envelope,
  file_bzn_client_v1alpha1_instant,
  file_bzn_client_v1alpha1_round,
  file_bzn_client_v1alpha1_state,
  op_block,
  WalletOp,
} from "../src/index.js";

// Khung mẫu dùng chung với test Java (ProtocolContractTest): hai phía phải ra cùng byte.
const fixture = Uint8Array.from(
  Buffer.from(
    readFileSync(new URL("../../../../protocol/testdata/envelope_balance_event.hex", import.meta.url), "utf8").trim(),
    "hex",
  ),
);

describe("protocol contract", () => {
  it("decodes the shared Java fixture", () => {
    const env = fromBinary(EnvelopeSchema, fixture);
    expect(env.op).toBe(WalletOp.BALANCE_EVENT);
    expect(env.seq).toBe(42n);
    const event = fromBinary(BalanceEventSchema, env.body);
    expect(event.eventId).toBe("019ae9a4-3c00-7000-8000-000000000001");
    expect(event.balance?.currency).toBe(Currency.VIN);
    expect(event.balance?.amount).toBe(123_456_789_012n);
    expect(event.balance?.epoch).toBe(3n);
    expect(event.balance?.version).toBe(17n);
  });

  it("encodes to the same bytes as Java", () => {
    const body = toBinary(
      BalanceEventSchema,
      create(BalanceEventSchema, {
        eventId: "019ae9a4-3c00-7000-8000-000000000001",
        balance: create(BalanceSchema, { currency: Currency.VIN, amount: 123_456_789_012n, epoch: 3n, version: 17n }),
      }),
    );
    const env = create(EnvelopeSchema, { op: WalletOp.BALANCE_EVENT, seq: 42n, body });
    expect(Buffer.from(toBinary(EnvelopeSchema, env)).toString("hex")).toBe(Buffer.from(fixture).toString("hex"));
  });

  it("keeps every op code inside its block and globally unique", () => {
    const seen = new Map<number, string>();
    const opEnums: DescEnum[] = [
      ...file_bzn_client_v1alpha1_envelope.enums,
      ...file_bzn_client_v1alpha1_round.enums,
      ...file_bzn_client_v1alpha1_instant.enums,
      ...file_bzn_client_v1alpha1_state.enums,
    ].filter((e) => e.name.endsWith("Op"));
    expect(opEnums.map((e) => e.name)).toEqual(["SystemOp", "WalletOp", "RoundOp", "InstantOp", "StateOp"]);
    for (const e of opEnums) {
      expect(hasOption(e, op_block)).toBe(true);
      const block = getOption(e, op_block);
      for (const v of e.values) {
        if (v.number === 0) continue;
        expect(Math.floor(v.number / 1000), v.name).toBe(block);
        expect(seen.has(v.number), `duplicate op ${v.number}`).toBe(false);
        seen.set(v.number, v.name);
      }
    }
  });
});
