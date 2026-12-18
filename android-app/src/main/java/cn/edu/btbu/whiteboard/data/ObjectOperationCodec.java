package cn.edu.btbu.whiteboard.data;

import cn.edu.btbu.whiteboard.core.ObjectDelta;
import cn.edu.btbu.whiteboard.core.ObjectWireCodec;
import cn.edu.btbu.whiteboard.data.db.ObjectOperationEntity;

final class ObjectOperationCodec {
    private ObjectOperationCodec() { }

    static ObjectOperationEntity encode(ObjectDelta delta) {
        return new ObjectOperationEntity(delta.getRoomId(), delta.getVersion().getCounter(),
                delta.getVersion().getDeviceId(), ObjectWireCodec.encode(delta));
    }

    static ObjectDelta decode(ObjectOperationEntity row) {
        return ObjectWireCodec.decode(row.boardId, row.counter, row.deviceId, row.payload);
    }
}
