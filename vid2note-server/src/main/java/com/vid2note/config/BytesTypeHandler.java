package com.vid2note.config;

import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * byte[] 统一走 getBytes/setBytes。
 * MyBatis 对 BLOB 列默认用 BlobTypeHandler（ResultSet.getBlob），而 sqlite-jdbc 3.46 未实现
 * getBlob（抛 SQLFeatureNotSupportedException: not implemented by SQLite JDBC driver）；
 * MySQL / SQLite 都支持 getBytes/setBytes，故全局替换，两个版本共用。
 */
public class BytesTypeHandler extends BaseTypeHandler<byte[]> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, byte[] parameter, JdbcType jdbcType) throws SQLException {
        ps.setBytes(i, parameter);
    }

    @Override
    public byte[] getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return rs.getBytes(columnName);
    }

    @Override
    public byte[] getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return rs.getBytes(columnIndex);
    }

    @Override
    public byte[] getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return cs.getBytes(columnIndex);
    }
}
