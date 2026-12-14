package bigwarp.scripts;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import bigwarp.landmarks.LandmarkTableModel;
import bigwarp.transforms.BigWarpTransform;
import net.imglib2.realtransform.AffineTransform2D;
import net.imglib2.realtransform.AffineTransform3D;
import net.imglib2.realtransform.inverse.DifferentiableRealTransform;
import net.imglib2.realtransform.inverse.RealTransformFiniteDerivatives;

public class JacobianDeterminantTest
{
	private static final double EPS = 1e-6;

	private static final int N_THREADS = 3;

	private static ExecutorService exec;

	@BeforeClass
	public static void setup()
	{
		exec = Executors.newFixedThreadPool( N_THREADS );
	}

	@AfterClass
	public static void teardown()
	{
		exec.shutdown();
	}

	/**
	 * An affine is not differentiable, so it is differentiated with finite
	 * differences, which are exact for a linear map: the determinant is that of
	 * its linear part everywhere on the grid.
	 */
	@Test
	public void testAffine3d() throws Exception
	{
		final AffineTransform3D affine = new AffineTransform3D();
		affine.set(
				1.0, 0.5, 0.0, 5.0,
				0.0, 2.0, 0.0, -2.0,
				0.3, 0.0, 3.0, 7.0 );

		final DifferentiableRealTransform t = JacobianDeterminant.toDifferentiable( affine, 0.01 );
		assertTrue( t instanceof RealTransformFiniteDerivatives );

		final OutputGrid grid = OutputGrid.create( 3, new double[] { -4, 0, 10 }, new double[] { 4, 6, 13 }, new double[] { 0.5 } );
		final float[][] planes = JacobianDeterminant.compute( t, grid, exec, N_THREADS );

		assertEquals( 7, planes.length );
		assertEquals( 17 * 13, planes[ 0 ].length );
		assertAll( planes, 6.0 );
	}

	/**
	 * A 2d grid has a single plane.
	 */
	@Test
	public void testAffine2d() throws Exception
	{
		final AffineTransform2D affine = new AffineTransform2D();
		affine.set(
				2.0, 1.0, 9.0,
				0.5, 3.0, -4.0 );

		final OutputGrid grid = OutputGrid.create( 2, new double[] { 0, 0 }, new double[] { 9, 4 }, null );
		final float[][] planes = JacobianDeterminant.compute(
				JacobianDeterminant.toDifferentiable( affine, 0.01 ), grid, exec, N_THREADS );

		assertEquals( 1, planes.length );
		assertEquals( 10 * 5, planes[ 0 ].length );
		assertAll( planes, 5.5 );
	}

	/**
	 * A thin plate spline solved by BigWarp from landmarks where every moving
	 * point is a uniform scale s of its target point. BigWarp's transformation
	 * maps target to moving, so it is that scale, and its determinant is s^2.
	 * The spline is unwrapped and differentiated exactly.
	 */
	@Test
	public void testTps2d() throws Exception
	{
		final double s = 2.0;
		final LandmarkTableModel ltm = new LandmarkTableModel( 2 );
		final double[][] tgt = { { 0, 0 }, { 10, 0 }, { 0, 10 }, { 10, 10 }, { 4, 6 }, { 7, 2 } };
		for ( final double[] p : tgt )
			ltm.add( new double[] { s * p[ 0 ], s * p[ 1 ] }, p );

		final BigWarpTransform bwt = new BigWarpTransform( ltm, BigWarpTransform.TPS );
		final DifferentiableRealTransform t = JacobianDeterminant.toDifferentiable( bwt.getTransformation( false ), 0.01 );
		assertFalse( "a thin plate spline should be differentiated exactly", t instanceof RealTransformFiniteDerivatives );
		assertEquals( 2, t.numSourceDimensions() );

		final OutputGrid grid = OutputGrid.create( 2, new double[] { -5, -5 }, new double[] { 15, 15 }, new double[] { 2.5 } );
		assertAll( JacobianDeterminant.compute( t, grid, exec, N_THREADS ), s * s );
	}

	/**
	 * As {@link #testTps2d()}, in 3d, where every point of the cube is a
	 * different plane.
	 */
	@Test
	public void testTps3d() throws Exception
	{
		final double s = 1.5;
		final LandmarkTableModel ltm = new LandmarkTableModel( 3 );
		for ( int i = 0; i < 8; i++ )
		{
			final double[] p = { 10 * ( i & 1 ), 10 * ( ( i >> 1 ) & 1 ), 10 * ( ( i >> 2 ) & 1 ) };
			ltm.add( new double[] { s * p[ 0 ], s * p[ 1 ], s * p[ 2 ] }, p );
		}
		ltm.add( new double[] { s * 3, s * 6, s * 2 }, new double[] { 3, 6, 2 } );

		final BigWarpTransform bwt = new BigWarpTransform( ltm, BigWarpTransform.TPS );
		final DifferentiableRealTransform t = JacobianDeterminant.toDifferentiable( bwt.getTransformation( false ), 0.01 );
		assertFalse( t instanceof RealTransformFiniteDerivatives );

		final OutputGrid grid = OutputGrid.create( 3, new double[] { 0, 0, 0 }, new double[] { 10, 10, 10 }, new double[] { 2 } );
		final float[][] planes = JacobianDeterminant.compute( t, grid, exec, N_THREADS );
		assertEquals( 6, planes.length );
		assertAll( planes, s * s * s );
	}

	@Test
	public void testExpandChunkSize()
	{
		assertEquals( "64,64,64", JacobianDeterminant.expandChunkSize( "64", 3 ) );
		assertEquals( "64,32,32", JacobianDeterminant.expandChunkSize( "64,32", 3 ) );
		assertEquals( "64,32", JacobianDeterminant.expandChunkSize( " 64, 32 ", 2 ) );
		assertEquals( null, JacobianDeterminant.expandChunkSize( "64,0", 2 ) );
		assertEquals( null, JacobianDeterminant.expandChunkSize( "a", 2 ) );
	}

	private static void assertAll( final float[][] planes, final double expected )
	{
		for ( int z = 0; z < planes.length; z++ )
			for ( int i = 0; i < planes[ z ].length; i++ )
				assertEquals( String.format( "determinant at plane %d, index %d", z, i ), expected, planes[ z ][ i ], EPS );
	}
}
