package cn.edu.btbu.whiteboard.server.room;

import java.security.SecureRandom;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
@Profile("!dev-echo")
public class RoomService {
    private static final String ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final int CODE_LENGTH = 6;
    private static final int MAX_ATTEMPTS = 10;
    private static final Pattern VALID_CODE = Pattern.compile(
            "[2-9A-HJ-NP-Z]{" + CODE_LENGTH + "}", Pattern.CASE_INSENSITIVE);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RoomStore store;
    private final Supplier<String> codes;

    @Autowired
    public RoomService(RoomStore store) {
        this(store, RoomService::newCode);
    }

    RoomService(RoomStore store, Supplier<String> codes) {
        this.store = store;
        this.codes = codes;
    }

    public RoomStore.Room createRoom() {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            try {
                return store.create(codes.get());
            } catch (DuplicateKeyException collision) {
                if (attempt == MAX_ATTEMPTS - 1) {
                    throw new RoomCodeUnavailableException(collision);
                }
            }
        }
        throw new IllegalStateException("Room code retry loop ended unexpectedly");
    }

    public Optional<RoomStore.Room> findByCode(String rawCode) {
        String code = rawCode.trim();
        if (!VALID_CODE.matcher(code).matches()) {
            throw new InvalidRoomCodeException();
        }
        return store.findByCode(code.toUpperCase(Locale.ROOT));
    }

    static String newCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return code.toString();
    }

    static final class InvalidRoomCodeException extends RuntimeException {
    }

    static final class RoomCodeUnavailableException extends RuntimeException {
        RoomCodeUnavailableException(DuplicateKeyException cause) {
            super(cause);
        }
    }
}
