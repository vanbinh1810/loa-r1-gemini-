import os
import sentencepiece as spm

sp = spm.SentencePieceProcessor()
sp.load("app/src/main/assets/kws/bpe.model")
raw = os.environ.get("CUSTOM_KEYWORDS", "BINH OI,BIN OY,BING OY")
phrases = [x.strip().upper() for x in raw.split(",") if x.strip()]
lines = []
for phrase in phrases:
    pieces = sp.encode_as_pieces(phrase)
    if pieces:
        lines.append(" ".join(pieces) + " @Binh Oi")
with open("app/src/main/assets/kws/keywords.txt", "w", encoding="utf-8") as f:
    f.write("\n".join(lines) + "\n")
print("Generated keywords.txt:\n" + "\n".join(lines))
